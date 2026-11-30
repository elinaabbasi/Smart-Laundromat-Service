package com.smartlaundromat.model;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

// A reservation as shown to a customer.
public record Reservation(long id, String machine, OffsetDateTime startsAt, OffsetDateTime endsAt,
                          String status, Payment payment) {
    // What the customer sends to book a machine.
    public record Request(Long machineId, Instant startsAt, Instant endsAt, String testPaymentMethod) {}

    // The reservations page: the customer's name, their reservations and the pricing rules.
    public record Page(String name, List<Reservation> reservations, Pricing pricing) {}

    // Block length in minutes, price per block in cents by machine type, and the most blocks allowed.
    public record Pricing(String currency, int blockMinutes, Map<String, Integer> blockRatesCents, int maxBlocks) {}

    // The state of a payment. UNPAID means no payment has been made yet.
    public enum PaymentStatus { UNPAID, SUCCEEDED, FAILED, REFUNDED }

    // The amount, currency and state of a payment.
    public record Payment(int amountCents, String currency, PaymentStatus status) {}
}
