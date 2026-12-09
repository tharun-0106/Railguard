package io.railguard.core.payment;

import io.railguard.core.outcome.DeclineCode;

/** How the customer pays. Part of the routing segment (method × amount band × bank × hour). */
public enum PaymentMethod {
    UPI_COLLECT(DeclineCode.Network.UPI),
    UPI_INTENT(DeclineCode.Network.UPI),
    CARD(DeclineCode.Network.CARD),
    NETBANKING(DeclineCode.Network.NETBANKING);

    private final DeclineCode.Network network;

    PaymentMethod(DeclineCode.Network network) {
        this.network = network;
    }

    /** The network whose decline codes this method's attempts carry. */
    public DeclineCode.Network network() {
        return network;
    }
}
