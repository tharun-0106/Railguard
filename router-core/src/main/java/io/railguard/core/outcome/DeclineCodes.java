package io.railguard.core.outcome;

import io.railguard.core.outcome.DeclineCode.Category;
import io.railguard.core.outcome.DeclineCode.Network;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The single decline-code table, shared by the simulator and the live router (DESIGN §8.6).
 *
 * <p>UPI codes are modelled on NPCI's published response codes and card codes on ISO 8583 response
 * codes; verify against the current specifications before using in production. Codes prefixed
 * {@code NB_} and {@code PSP_} are Railguard's own normalised codes for netbanking and PSP gateway
 * errors. The table is immutable.
 */
public final class DeclineCodes {

    // UPI, business
    public static final DeclineCode UPI_INVALID_PIN = business("ZM", Network.UPI, "Invalid UPI PIN");
    public static final DeclineCode UPI_INSUFFICIENT_FUNDS =
            business("Z9", Network.UPI, "Insufficient funds in payer account");
    public static final DeclineCode UPI_TXN_LIMIT = business("Z8", Network.UPI, "Per-transaction limit exceeded");
    public static final DeclineCode UPI_FREQUENCY_LIMIT =
            business("Z7", Network.UPI, "Transaction frequency limit exceeded");
    public static final DeclineCode UPI_PIN_TRIES = business("Z6", Network.UPI, "Number of PIN tries exceeded");
    public static final DeclineCode UPI_RISK = business("U16", Network.UPI, "Risk threshold exceeded");
    public static final DeclineCode UPI_COLLECT_EXPIRED = business("U69", Network.UPI, "Collect request expired");
    public static final DeclineCode UPI_CUSTOMER_DECLINED =
            business("ZA", Network.UPI, "Transaction declined by customer");
    public static final DeclineCode UPI_ACCOUNT_BLOCKED = business("YE", Network.UPI, "Payer account blocked or frozen");
    public static final DeclineCode UPI_NO_ACCOUNT = business("XH", Network.UPI, "Payer account does not exist");
    // UPI, technical
    public static final DeclineCode UPI_CBS_OFFLINE = technical("XY", Network.UPI, "Payer bank core banking offline");
    public static final DeclineCode UPI_DEBIT_FAILED = technical("U30", Network.UPI, "Debit failed at payer bank");

    // Card (ISO 8583), business
    public static final DeclineCode CARD_DO_NOT_HONOUR = business("CARD_05", Network.CARD, "Do not honour");
    public static final DeclineCode CARD_INSUFFICIENT_FUNDS = business("CARD_51", Network.CARD, "Insufficient funds");
    public static final DeclineCode CARD_EXPIRED = business("CARD_54", Network.CARD, "Expired card");
    public static final DeclineCode CARD_INCORRECT_PIN = business("CARD_55", Network.CARD, "Incorrect PIN");
    public static final DeclineCode CARD_LIMIT = business("CARD_61", Network.CARD, "Exceeds amount limit");
    // Card, technical
    public static final DeclineCode CARD_ISSUER_INOPERATIVE =
            technical("CARD_91", Network.CARD, "Issuer or switch inoperative");
    public static final DeclineCode CARD_SYSTEM_MALFUNCTION = technical("CARD_96", Network.CARD, "System malfunction");

    // Netbanking, business
    public static final DeclineCode NB_CANCELLED = business("NB_CANCELLED", Network.NETBANKING, "Cancelled by customer");
    public static final DeclineCode NB_INSUFFICIENT_FUNDS =
            business("NB_INSUFFICIENT_FUNDS", Network.NETBANKING, "Insufficient funds");
    // Netbanking, technical
    public static final DeclineCode NB_BANK_DOWN = technical("NB_BANK_DOWN", Network.NETBANKING, "Bank site unavailable");

    // PSP gateway, technical (any method)
    public static final DeclineCode PSP_GATEWAY_ERROR = technical("PSP_5XX", Network.PSP, "PSP gateway error");
    public static final DeclineCode PSP_DOWNSTREAM_ERROR =
            technical("PSP_DOWNSTREAM", Network.PSP, "PSP could not reach the network");

    private static final List<DeclineCode> ALL = List.of(
            UPI_INVALID_PIN, UPI_INSUFFICIENT_FUNDS, UPI_TXN_LIMIT, UPI_FREQUENCY_LIMIT, UPI_PIN_TRIES,
            UPI_RISK, UPI_COLLECT_EXPIRED, UPI_CUSTOMER_DECLINED, UPI_ACCOUNT_BLOCKED, UPI_NO_ACCOUNT,
            UPI_CBS_OFFLINE, UPI_DEBIT_FAILED,
            CARD_DO_NOT_HONOUR, CARD_INSUFFICIENT_FUNDS, CARD_EXPIRED, CARD_INCORRECT_PIN, CARD_LIMIT,
            CARD_ISSUER_INOPERATIVE, CARD_SYSTEM_MALFUNCTION,
            NB_CANCELLED, NB_INSUFFICIENT_FUNDS, NB_BANK_DOWN,
            PSP_GATEWAY_ERROR, PSP_DOWNSTREAM_ERROR);

    static {
        List<String> codes = new ArrayList<>(ALL.stream().map(DeclineCode::code).toList());
        codes.sort(Comparator.naturalOrder());
        for (int i = 1; i < codes.size(); i++) {
            if (codes.get(i).equals(codes.get(i - 1))) {
                throw new ExceptionInInitializerError("duplicate decline code " + codes.get(i));
            }
        }
    }

    private DeclineCodes() {}

    /** Every code, in declaration order. */
    public static List<DeclineCode> all() {
        return ALL;
    }

    /** Codes of one network and category, in declaration order. */
    public static List<DeclineCode> of(Network network, Category category) {
        return ALL.stream().filter(c -> c.network() == network && c.category() == category).toList();
    }

    /** Looks up a code as reported by a network or PSP. */
    public static Optional<DeclineCode> find(String code) {
        return ALL.stream().filter(c -> c.code().equals(code)).findFirst();
    }

    /**
     * Classifies a reported code.
     *
     * @throws IllegalArgumentException if the code is not in the table
     */
    public static DeclineCode require(String code) {
        return find(code).orElseThrow(() -> new IllegalArgumentException("unknown decline code " + code));
    }

    private static DeclineCode business(String code, Network network, String description) {
        return new DeclineCode(code, network, Category.BUSINESS, description);
    }

    private static DeclineCode technical(String code, Network network, String description) {
        return new DeclineCode(code, network, Category.TECHNICAL, description);
    }
}
