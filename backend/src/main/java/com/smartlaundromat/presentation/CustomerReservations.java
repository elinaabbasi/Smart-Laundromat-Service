package com.smartlaundromat.presentation;

import java.security.Principal;
import java.util.Optional;

import com.smartlaundromat.business.ReservationService;
import com.smartlaundromat.model.Reservation;
import com.smartlaundromat.model.Reservation.Page;
import com.smartlaundromat.model.Reservation.Request;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Customer API for reservations. Only signed-in customers can use it (see SecurityConfig).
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

    // Books and pays for a machine. Returns 201, or 402 if the payment is declined.
    @PostMapping
    public ResponseEntity<?> createReservation(@RequestBody Request request, Principal customer) {
        Optional<Reservation> reservation = reservations.createReservation(customer.getName(), request);
        // Empty means the payment was declined, so answer 402.
        if (reservation.isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                    HttpStatus.PAYMENT_REQUIRED, "Payment was declined. Try another payment method.");
            return ResponseEntity.of(problem).build();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(reservation.get());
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
