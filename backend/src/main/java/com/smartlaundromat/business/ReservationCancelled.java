package com.smartlaundromat.business;

// Event: a reservation was cancelled, either by the customer or because its machine was deactivated.
// refundedCents is 0 when nothing was refunded (for example, an unpaid reservation).
public record ReservationCancelled(long customerId, long reservationId, String machineName,
                                   int refundedCents, String currency, Reason reason) {
    // Why the reservation was cancelled. It decides the wording of the notification.
    public enum Reason { CUSTOMER_REQUEST, MACHINE_DEACTIVATED, ADMIN_REQUEST }
}
