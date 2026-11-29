package com.smartlaundromat.business;

// event: reservation paid for and confirmed
public record ReservationConfirmed(long customerId, long reservationId, String machineName) {}
