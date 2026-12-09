package com.smartlaundromat.model;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

// A reservation as shown to a customer.
// orderNumber is the order it was bought in, or null for reservations made before orders existed.
public record Reservation(long id, String machine, OffsetDateTime startsAt, OffsetDateTime endsAt,
                          String status, Payment payment, String orderNumber) {

    // The reservations page: the customer's name, their reservations and the pricing rules.
    public record Page(String name, List<Reservation> reservations, Pricing pricing) {}

    // Block length in minutes, price per block in cents by machine type, the most blocks allowed,
    // and the sales tax rate (0.13 = 13% HST) added at checkout.
    public record Pricing(String currency, int blockMinutes, Map<String, Integer> blockRatesCents, int maxBlocks,
                          BigDecimal taxRate) {}

    // The states a reservation can be in, and the only moves allowed between them.
    // Confirmed -> Payment Failed: the card was declined while booking.
    // Confirmed -> Cancelled: the customer cancelled, or an admin deactivated the machine.
    // Payment Failed and Cancelled are final: nothing can move out of them.
    // The label is the text stored in the database.
    public enum Status {
        CONFIRMED("Confirmed"), PAYMENT_FAILED("Payment Failed"), CANCELLED("Cancelled");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        // True if a reservation in this state may move to the next state.
        public boolean canMoveTo(Status next) {
            return this == CONFIRMED && (next == PAYMENT_FAILED || next == CANCELLED);
        }

        // The state for a label read from the database.
        public static Status fromLabel(String label) {
            for (Status status : values()) {
                if (status.label.equals(label)) return status;
            }
            throw new IllegalArgumentException("Unknown reservation status: " + label);
        }
    }

    // The state of a payment. UNPAID means no payment has been made yet.
    // A SUCCEEDED payment can only become REFUNDED. FAILED and REFUNDED are final.
    public enum PaymentStatus { UNPAID, SUCCEEDED, FAILED, REFUNDED }

    // The amount, currency and state of a payment.
    public record Payment(int amountCents, String currency, PaymentStatus status) {}
}
