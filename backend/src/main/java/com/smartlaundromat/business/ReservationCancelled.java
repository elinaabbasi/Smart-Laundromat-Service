package com.smartlaundromat.business;

// event: reservation cancelled (deactivated machine) and refunded
public record ReservationCancelled(long customerId, long reservationId, String machineName,
                                   int refundedCents, String currency) {}
                                   // refundedCents is 0 when nothing was refunded (e.g., unpaid reservation)