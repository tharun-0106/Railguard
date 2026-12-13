--------------------------- MODULE Railguard_broken ---------------------------
\* A deliberately broken router: it cascades on a timeout as well as on a technical decline.
\* A timeout hides the bank's state, so the timed-out attempt may already have charged the
\* customer, or may charge them later. TLC must find a double charge (NoDoubleCharge), which shows
\* the model catches the bug the cascade rules exist to prevent.
\*
\* Everything else is the main model: Railguard_broken.cfg replaces only MayCascade with
\* BrokenMayCascade.
EXTENDS Railguard

BrokenMayCascade(r) == r \in {"technical", "timeout"}

=============================================================================
