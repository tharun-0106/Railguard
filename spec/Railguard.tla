------------------------------ MODULE Railguard ------------------------------
\* Model of Railguard's cascade and pending resolution (DESIGN §10).
\*
\* Payment intents are routed to PSPs. A PSP answers each attempt with a success, a business or
\* technical decline, pending, or a timeout. The bank settles indeterminate attempts later, and
\* their webhooks may be lost, so the router sends status checks. A check must pass the gate:
\* the NPCI minimum delay, the per-attempt cap in a sliding window, the peak-hour cap on
\* non-customer checks, and the bank's capacity. A technical decline may cascade to an untried PSP.
\*
\* The routing policy and the check allocator are left arbitrary. The router may pick any untried
\* PSP, and may check any unresolved indeterminate attempt, customer-initiated or not, whenever
\* the gate allows it. The rules act only as guards, so the properties hold for any policy and
\* allocator. Mirrors io.railguard.core.cascade.IntentCascade and
\* io.railguard.core.status.StatusCheckGate.
\*
\* Time is discrete and ages saturate:
\*   - an attempt's age runs until the router learns its outcome, and saturates at MinDelay;
\*   - an intent's elapsed time runs from its first attempt until it ends, and saturates just
\*     past UserBudget;
\*   - check times are kept as ages within the window, and stop aging once the attempt is
\*     resolved, as the gate forgets an attempt it will not check again.
\* Time can therefore run forever while the state space stays finite.
EXTENDS Naturals, Sequences, FiniteSets, TLC

CONSTANTS
    Intents,      \* payment intents
    PSPs,         \* payment service providers
    MaxAttempts,  \* attempts per intent, cascades included (CascadeRules.maxAttempts)
    UserBudget,   \* a cascade starts only if the first attempt is at most this old
    MinDelay,     \* NPCI: no status check before an attempt is this old
    Window,       \* NPCI: sliding window of the per-attempt cap
    MaxChecks,    \* NPCI: at most this many checks of one attempt per window
    BankCap,      \* the bank's status-API capacity: checks per tick (token bucket, no burst)
    PeakCap,      \* peak hours: non-customer checks per tick
    DayLen,       \* ticks per simulated day
    Peak          \* the peak ticks of the day

ASSUME
    /\ Intents # {} /\ PSPs # {}
    /\ MaxAttempts \in Nat \ {0}
    /\ {UserBudget, MinDelay, BankCap, PeakCap} \subseteq Nat
    /\ {Window, MaxChecks, DayLen} \subseteq Nat \ {0}
    /\ Peak \subseteq 0..(DayLen - 1)

Responses     == {"success", "business", "technical", "pending", "timeout"}
Indeterminate == {"pending", "timeout"}
Truths        == {"open", "success", "failed"}
States        == {"created", "attempting", "indeterminate", "cascading", "succeeded", "failed"}
FinalStates   == {"succeeded", "failed"}

Min(a, b) == IF a <= b THEN a ELSE b

\* Guards compare an attempt's age only with MinDelay, and an intent's elapsed time only with
\* UserBudget, so both saturate there.
MaxAge     == MinDelay
MaxElapsed == UserBudget + 1
\* firstCheckAge of an attempt that was never checked.
NoCheck    == MaxAge + 1

\* The responses after which an intent may cascade. Only a technical decline is a definite
\* failure that leaves nothing charged. The broken variant (Railguard_broken.tla) overrides this.
MayCascade(r) == r = "technical"

VARIABLES
    istate,      \* istate[i]: IntentCascade.State of intent i
    att,         \* att[i]: the attempts of intent i, oldest first
    elapsed,     \* elapsed[i]: time since intent i's first attempt
    tod,         \* tick of the day
    bankTick,    \* checks the bank received this tick
    peakNcTick   \* non-customer checks sent this tick

vars == <<istate, att, elapsed, tod, bankTick, peakNcTick>>

Attempt == [psp           : PSPs,
            resp          : {"none"} \cup Responses,   \* the PSP's synchronous answer
            truth         : Truths,                    \* the bank's real state; "success" = money captured
            known         : BOOLEAN,                   \* the router has learned the final outcome
            hook          : {"none", "inflight", "done"},
            age           : 0..MaxAge,                 \* since the attempt was sent, until known
            checks        : Seq(0..(Window - 1)),      \* ages of its checks still inside the window
            firstCheckAge : 0..NoCheck]

TypeOK ==
    /\ istate \in [Intents -> States]
    /\ att \in [Intents -> Seq(Attempt)]
    /\ \A i \in Intents : Len(att[i]) <= MaxAttempts
    /\ elapsed \in [Intents -> 0..MaxElapsed]
    /\ tod \in 0..(DayLen - 1)
    /\ bankTick \in Nat
    /\ peakNcTick \in Nat

Tried(i)   == {att[i][n].psp : n \in DOMAIN att[i]}
Untried(i) == PSPs \ Tried(i)

NewAttempt(p) == [psp |-> p, resp |-> "none", truth |-> "open", known |-> FALSE, hook |-> "none",
                  age |-> 0, checks |-> <<>>, firstCheckAge |-> NoCheck]

\* The bank's truth after each response. A timeout hides it: the PSP may already have charged.
TruthsFor(r) ==
    CASE r = "success"                     -> {"success"}
      [] r \in {"business", "technical"}   -> {"failed"}
      [] r = "pending"                     -> {"open"}
      [] r = "timeout"                     -> Truths

\* IntentCascade.onResponse.
AfterResponse(i, r) ==
    IF r = "success" THEN "succeeded"
    ELSE IF /\ MayCascade(r)
            /\ Len(att[i]) < MaxAttempts
            /\ elapsed[i] <= UserBudget
            /\ Untried(i) # {}
         THEN "cascading"
    ELSE IF r \in Indeterminate THEN "indeterminate"
    ELSE "failed"

\* IntentCascade.onResolved: learning the outcome of an intent's indeterminate attempt ends it.
\* A late outcome of any other attempt changes nothing.
AfterLearning(i, n, t) ==
    IF n = Len(att[i]) /\ istate[i] = "indeterminate"
    THEN IF t = "success" THEN "succeeded" ELSE "failed"
    ELSE istate[i]

\* StatusCheckGate.evaluate, for one bank.
GateAllows(a, customer) ==
    /\ a.age >= MinDelay
    /\ Len(a.checks) < MaxChecks
    /\ bankTick < BankCap
    /\ customer \/ tod \notin Peak \/ peakNcTick < PeakCap

-----------------------------------------------------------------------------

Init ==
    /\ istate = [i \in Intents |-> "created"]
    /\ att = [i \in Intents |-> <<>>]
    /\ elapsed = [i \in Intents |-> 0]
    /\ tod = 0
    /\ bankTick = 0
    /\ peakNcTick = 0

\* IntentCascade.begin: only a new or cascading intent starts an attempt, at an untried PSP.
Begin(i, p) ==
    /\ istate[i] \in {"created", "cascading"}
    /\ p \in Untried(i)
    /\ att' = [att EXCEPT ![i] = Append(@, NewAttempt(p))]
    /\ istate' = [istate EXCEPT ![i] = "attempting"]
    /\ UNCHANGED <<elapsed, tod, bankTick, peakNcTick>>

\* The PSP answers the attempt in flight; the router applies the cascade rules.
Respond(i) ==
    /\ istate[i] = "attempting"
    /\ \E r \in Responses : \E t \in TruthsFor(r) :
        LET n == Len(att[i]) IN
        /\ att' = [att EXCEPT ![i][n] =
                    [@ EXCEPT !.resp  = r,
                              !.truth = t,
                              !.known = r \notin Indeterminate,
                              \* a timeout the bank already settled sends its webhook now
                              !.hook  = IF r = "timeout" /\ t # "open" THEN "inflight" ELSE "none"]]
        /\ istate' = [istate EXCEPT ![i] = AfterResponse(i, r)]
    /\ UNCHANGED <<elapsed, tod, bankTick, peakNcTick>>

\* The bank settles an indeterminate attempt and sends its webhook.
BankResolve(i) ==
    /\ \E n \in DOMAIN att[i], t \in {"success", "failed"} :
        /\ att[i][n].resp \in Indeterminate
        /\ att[i][n].truth = "open"
        /\ att' = [att EXCEPT ![i][n] = [@ EXCEPT !.truth = t, !.hook = "inflight"]]
    /\ UNCHANGED <<istate, elapsed, tod, bankTick, peakNcTick>>

\* A webhook in flight arrives, or is lost.
Webhook(i) ==
    /\ \E n \in DOMAIN att[i] :
        /\ att[i][n].hook = "inflight"
        /\ \/ /\ att' = [att EXCEPT ![i][n] = [@ EXCEPT !.hook = "done", !.known = TRUE]]
              /\ istate' = [istate EXCEPT ![i] = AfterLearning(i, n, att[i][n].truth)]
           \/ /\ att' = [att EXCEPT ![i][n] = [@ EXCEPT !.hook = "done"]]
              /\ UNCHANGED istate
    /\ UNCHANGED <<elapsed, tod, bankTick, peakNcTick>>

\* A status check of an unresolved indeterminate attempt, sent only if the gate allows it.
\* It returns the bank's state: final, or still pending.
StatusCheck(i, customer) ==
    /\ \E n \in DOMAIN att[i] :
        LET a == att[i][n] IN
        /\ a.resp \in Indeterminate
        /\ ~a.known
        /\ GateAllows(a, customer)
        /\ att' = [att EXCEPT ![i][n] =
                    [@ EXCEPT !.checks        = Append(@, 0),
                              !.firstCheckAge = IF @ = NoCheck THEN a.age ELSE @,
                              !.known         = a.truth # "open"]]
        /\ istate' = IF a.truth # "open"
                     THEN [istate EXCEPT ![i] = AfterLearning(i, n, a.truth)]
                     ELSE istate
    /\ bankTick' = bankTick + 1
    /\ peakNcTick' = IF ~customer /\ tod \in Peak THEN peakNcTick + 1 ELSE peakNcTick
    /\ UNCHANGED <<elapsed, tod>>

\* Checks one tick older, dropping those that leave the window.
Older(s) == SelectSeq([k \in DOMAIN s |-> s[k] + 1], LAMBDA x : x < Window)

Tick ==
    /\ att' = [i \in Intents |-> [n \in DOMAIN att[i] |->
                  IF att[i][n].known THEN att[i][n]
                  ELSE [att[i][n] EXCEPT !.age = Min(@ + 1, MaxAge), !.checks = Older(@)]]]
    /\ elapsed' = [i \in Intents |->
                  IF istate[i] \in {"created"} \cup FinalStates THEN elapsed[i]
                  ELSE Min(elapsed[i] + 1, MaxElapsed)]
    /\ tod' = (tod + 1) % DayLen
    /\ bankTick' = 0
    /\ peakNcTick' = 0
    /\ UNCHANGED istate

Next ==
    \/ Tick
    \/ \E i \in Intents :
        \/ \E p \in PSPs : Begin(i, p)
        \/ Respond(i)
        \/ BankResolve(i)
        \/ Webhook(i)
        \/ \E c \in BOOLEAN : StatusCheck(i, c)

\* Fairness. Time passes, the router starts attempts, PSPs answer, banks settle, and webhooks
\* arrive or are lost; a webhook may be lost every time. Status checks are strongly fair: a check
\* the gate allows again and again is eventually sent. That is the assumption "the status check
\* eventually succeeds" under which every intent must end.
Fairness ==
    /\ WF_vars(Tick)
    /\ \A i \in Intents :
        /\ WF_vars(\E p \in PSPs : Begin(i, p))
        /\ WF_vars(Respond(i))
        /\ WF_vars(BankResolve(i))
        /\ WF_vars(Webhook(i))
        /\ SF_vars(\E c \in BOOLEAN : StatusCheck(i, c))

Spec == Init /\ [][Next]_vars /\ Fairness

-----------------------------------------------------------------------------
\* Safety: stated over the recorded state, not over the guards.

\* R3: at most one attempt per intent ever captures money.
NoDoubleCharge ==
    \A i \in Intents :
        Cardinality({n \in DOMAIN att[i] : att[i][n].truth = "success"}) <= 1

\* R1: no attempt follows a business decline.
NoBusinessRetry ==
    \A i \in Intents : \A n \in DOMAIN att[i] :
        n < Len(att[i]) => att[i][n].resp # "business"

\* R2: no attempt follows a pending or timed-out one.
NoCascadeFromIndeterminate ==
    \A i \in Intents : \A n \in DOMAIN att[i] :
        n < Len(att[i]) => att[i][n].resp \notin Indeterminate

\* R4, R5: minimum delay, per-attempt cap in the window, peak-hour cap, bank capacity.
ChecksWithinLimits ==
    /\ \A i \in Intents : \A n \in DOMAIN att[i] :
        /\ att[i][n].firstCheckAge = NoCheck \/ att[i][n].firstCheckAge >= MinDelay
        /\ Len(att[i][n].checks) <= MaxChecks
    /\ bankTick <= BankCap
    /\ tod \in Peak => peakNcTick <= PeakCap

\* Liveness: every intent eventually ends, and stays ended.
EventuallyFinal == \A i \in Intents : <>[](istate[i] \in FinalStates)

\* Intents and PSPs are interchangeable. Symmetry reduction is sound for the safety checks only;
\* the liveness configuration does not use it.
Symmetry == Permutations(Intents) \cup Permutations(PSPs)

=============================================================================
