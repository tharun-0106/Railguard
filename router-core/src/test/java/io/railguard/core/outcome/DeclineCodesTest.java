package io.railguard.core.outcome;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.outcome.DeclineCode.Category;
import io.railguard.core.outcome.DeclineCode.Network;
import io.railguard.core.payment.PaymentMethod;
import java.util.HashSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class DeclineCodesTest {

    @ParameterizedTest(name = "{0} is {1} on {2}")
    @CsvSource({
        "ZM, BUSINESS, UPI",
        "Z9, BUSINESS, UPI",
        "Z8, BUSINESS, UPI",
        "U16, BUSINESS, UPI",
        "U69, BUSINESS, UPI",
        "XY, TECHNICAL, UPI",
        "U30, TECHNICAL, UPI",
        "CARD_51, BUSINESS, CARD",
        "CARD_05, BUSINESS, CARD",
        "CARD_91, TECHNICAL, CARD",
        "CARD_96, TECHNICAL, CARD",
        "NB_CANCELLED, BUSINESS, NETBANKING",
        "NB_BANK_DOWN, TECHNICAL, NETBANKING",
        "PSP_5XX, TECHNICAL, PSP",
        "PSP_DOWNSTREAM, TECHNICAL, PSP",
    })
    void classifiesKnownCodes(String code, Category category, Network network) {
        DeclineCode decline = DeclineCodes.require(code);

        assertThat(decline.category()).isEqualTo(category);
        assertThat(decline.network()).isEqualTo(network);
    }

    @Test
    void codesAreUnique() {
        var seen = new HashSet<String>();
        for (DeclineCode code : DeclineCodes.all()) {
            assertThat(seen.add(code.code())).as("duplicate %s", code.code()).isTrue();
        }
    }

    @Test
    void everyCodeHasExactlyOneCategoryAndADescription() {
        for (DeclineCode code : DeclineCodes.all()) {
            assertThat(code.isBusiness()).isNotEqualTo(code.isTechnical());
            assertThat(code.description()).isNotBlank();
        }
    }

    @ParameterizedTest
    @EnumSource(PaymentMethod.class)
    void everyMethodHasBusinessAndTechnicalCodes(PaymentMethod method) {
        assertThat(DeclineCodes.of(method.network(), Category.BUSINESS)).isNotEmpty();
        assertThat(DeclineCodes.of(method.network(), Category.TECHNICAL)).isNotEmpty();
    }

    @Test
    void pspGatewayCodesAreAllTechnical() {
        assertThat(DeclineCodes.of(Network.PSP, Category.BUSINESS)).isEmpty();
        assertThat(DeclineCodes.of(Network.PSP, Category.TECHNICAL)).isNotEmpty();
    }

    @Test
    void unknownCodeIsRejected() {
        assertThat(DeclineCodes.find("NOPE")).isEmpty();
        assertThatThrownBy(() -> DeclineCodes.require("NOPE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("NOPE");
    }
}
