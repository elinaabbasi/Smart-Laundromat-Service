package com.smartlaundromat.presentation;

import java.security.Principal;

import com.smartlaundromat.business.ReservationService;
import com.smartlaundromat.model.Reservation;
import com.smartlaundromat.model.Reservation.Page;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Customer API for reservations. New bookings are made through the cart (CustomerCart).
// Only signed-in customers can use it (see SecurityConfig).
@RestController
@RequestMapping("/api/reservations")
public class CustomerReservations {
    private final ReservationService reservations;

    // Spring supplies what this class needs.
    public CustomerReservations(ReservationService reservations) {
        this.reservations = reservations;
    }

    // The signed-in customer's own reservations.
    @GetMapping
    public Page reservations(Principal customer) {
        return reservations.listForCustomer(customer.getName());
    }

    // Cancels one of the customer's own upcoming reservations and refunds it.
    // 200 with the cancelled reservation, 404 if it is not theirs, 409 if it cannot be cancelled,
    // 502 if Stripe could not refund it (then nothing changes).
    // It is a POST action, not DELETE, because the reservation is kept as a record.
    @PostMapping("/{id}/cancel")
    public Reservation cancelReservation(@PathVariable long id, Principal customer) {
        return reservations.cancelReservation(customer.getName(), id);
    }
}
