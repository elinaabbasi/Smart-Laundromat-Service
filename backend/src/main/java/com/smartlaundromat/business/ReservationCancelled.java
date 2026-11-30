package com.smartlaundromat.business;

// Event: a reservation was cancelled because its machine was deactivated.
// refundedCents is 0 when nothing was refunded (for example, an unpaid reservation).
public record ReservationCancelled(long customerId, long reservationId, String machineName,
                                   int refundedCents, String currency) {}