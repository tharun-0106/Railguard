package io.railguard.loadtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.DeclineCode;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.LongRange;
import org.junit.jupiter.api.Test;

class PaymentMixTest {

    private static final PaymentMix MIX = PaymentMix.baseline(Path.of(".."), 42);

    @Test
    void sameSeedSameMix() {
        PaymentMix again = PaymentMix.baseline(Path.of(".."), 42);
        for (long n = 0; n < 500; n++) {
            PaymentMix.Intent a = MIX.intent(n);
            assertThat(again.intent(n)).isEqualTo(a);
            assertThat(describe(again.attempt(n, 1, a, "psp-b"))).isEqualTo(describe(MIX.attempt(n, 1, a, "psp-b")));
        }
    }

    @Test
    void differentSeedDifferentMix() {
        PaymentMix other = PaymentMix.baseline(Path.of(".."), 43);
        long same = 0;
        for (long n = 0; n < 500; n++) {
            if (other.intent(n).equals(MIX.intent(n))) {
                same++;
            }
        }
        assertThat(same).isLessThan(50);
    }

    @Test
    void methodAndBankSharesMatchTheBaselineWorld() {
        int n = 100_000;
        Map<PaymentMethod, Integer> methods = new EnumMap<>(PaymentMethod.class);
        int bankA = 0;
        for (long i = 0; i < n; i++) {
            PaymentMix.Intent intent = MIX.intent(i);
            methods.merge(intent.method(), 1, Integer::sum);
            if (intent.bank().equals("bank-a")) {
                bankA++;
            }
            assertThat(intent.amountPaise()).isGreaterThanOrEqualTo(100);
        }
        assertThat(methods.get(PaymentMethod.UPI_INTENT) / (double) n).isCloseTo(0.55, within(0.01));
        assertThat(methods.get(PaymentMethod.UPI_COLLECT) / (double) n).isCloseTo(0.15, within(0.01));
        assertThat(methods.get(PaymentMethod.CARD) / (double) n).isCloseTo(0.20, within(0.01));
        assertThat(methods.get(PaymentMethod.NETBANKING) / (double) n).isCloseTo(0.10, within(0.01));
        assertThat(bankA / (double) n).isCloseTo(0.22, within(0.01));
        assertThat(MIX.banks()).hasSize(8);
        assertThat(MIX.psps()).containsExactly("psp-a", "psp-b", "psp-c", "psp-d");
    }

    @Test
    void outcomeMixIsTheBaselineCalibration() {
        int n = 200_000;
        int success = 0;
        int business = 0;
        int indeterminate = 0;
        for (long i = 0; i < n; i++) {
            PaymentMix.Intent intent = MIX.intent(i);
            Outcome r = MIX.attempt(i, 1, intent, MIX.psps().get((int) (i % 4))).response();
            switch (r) {
                case Outcome.Success s -> success++;
                case Outcome.BusinessDecline d -> business++;
                case Outcome.Pending p -> indeterminate++;
                case Outcome.Timeout t -> indeterminate++;
                default -> { }
            }
        }
        // DESIGN §6 calibration: business declines around 5% or under, pending low single digits
        assertThat(business / (double) n).isBetween(0.03, 0.07);
        assertThat(indeterminate / (double) n).isBetween(0.005, 0.05);
        assertThat(success / (double) n).isGreaterThan(0.85);
    }

    /** The service's rule (Outcomes.parse): the code's category matches, its network is the method's or the PSP's. */
    @Property(tries = 2_000)
    void everyDeclineCodeIsOneTheServiceAccepts(@ForAll @LongRange(min = 0, max = 10_000_000) long n,
            @ForAll @IntRange(min = 1, max = 3) int attempt, @ForAll @IntRange(min = 0, max = 3) int psp) {
        PaymentMix.Intent intent = MIX.intent(n);
        PaymentMix.Attempt a = MIX.attempt(n, attempt, intent, MIX.psps().get(psp));
        for (Outcome o : a.needsWebhook() ? List.of(a.response(), a.finalOutcome()) : List.of(a.response())) {
            DeclineCode code = switch (o) {
                case Outcome.BusinessDecline d -> {
                    assertThat(d.code().category()).isEqualTo(DeclineCode.Category.BUSINESS);
                    yield d.code();
                }
                case Outcome.TechnicalDecline d -> {
                    assertThat(d.code().category()).isEqualTo(DeclineCode.Category.TECHNICAL);
                    yield d.code();
                }
                default -> null;
            };
            if (code != null) {
                assertThat(code.network()).isIn(DeclineCode.Network.PSP, intent.method().network());
                assertThat(PaymentMix.declineCode(o)).isEqualTo(code.code());
            } else {
                assertThat(PaymentMix.declineCode(o)).isNull();
            }
        }
        if (a.needsWebhook()) {
            assertThat(a.finalOutcome().isFinal()).isTrue();
            assertThat(a.webhookDelayMs()).isBetween(PaymentMix.MIN_WEBHOOK_DELAY_MS, PaymentMix.MAX_WEBHOOK_DELAY_MS);
        } else {
            assertThat(a.finalOutcome()).isNull();
        }
        assertThat(a.latencyMs()).isPositive();
    }

    private static String describe(PaymentMix.Attempt a) {
        return a.response().kind() + "/" + PaymentMix.declineCode(a.response()) + "/" + a.latencyMs() + "/"
                + (a.finalOutcome() == null ? "-" : a.finalOutcome().kind()) + "/" + a.webhookDelayMs();
    }
}
