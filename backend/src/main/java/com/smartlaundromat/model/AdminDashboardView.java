package com.smartlaundromat.model;

import java.time.OffsetDateTime;
import java.util.List;

import com.smartlaundromat.model.Machine.Details;

// Everything the admin dashboard shows.
public record AdminDashboardView(String name, List<Details> machines, List<AdminReservation> reservations,
                                 List<AdminPayment> payments, List<AdminCustomer> customers) {
    // One account, and whether it is active (can sign in) or disabled.
    public record AdminCustomer(long id, String name, String email, String role, boolean active) {}

    // One reservation row, with the customer's name and email.
    public record AdminReservation(long id, String machine, OffsetDateTime startsAt, OffsetDateTime endsAt,
                                   String status, String customerName, String customerEmail) {}

    // One payment attempt.
    public record AdminPayment(long id, long reservationId, int amountCents, String currency,
                               String status, OffsetDateTime attemptedAt) {}

    // The counts shown in the admin summary.
    public record Summary(long machines, long reservations, long completedPayments) {}
}
