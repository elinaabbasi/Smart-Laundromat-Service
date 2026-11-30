package com.smartlaundromat.business;

// Event: a reservation was paid for and confirmed.
public record ReservationConfirmed(long customerId, long reservationId, String machineName) {}
