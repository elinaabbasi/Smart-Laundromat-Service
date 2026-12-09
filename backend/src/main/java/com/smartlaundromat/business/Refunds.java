package com.smartlaundromat.business;

import com.smartlaundromat.dataaccess.ReservationRepository;
import com.smartlaundromat.dataaccess.ReservationRepository.PaidPayment;

import org.springframework.stereotype.Component;

// Refunds a cancelled reservation's payment through Stripe and records it.
// Used both when a customer cancels and when an admin deactivates a machine.
@Component
class Refunds {
    private final ReservationRepository reservations;
    private final PaymentGateway payments;

    Refunds(ReservationRepository reservations, PaymentGateway payments) {
        this.reservations = reservations;
        this.payments = payments;
    }

    // Refunds the reservation's successful payment, if it has one, and returns it.
    // Must run inside the caller's transaction: if Stripe fails, the exception rolls everything back.
    PaidPayment refundIfPaid(long reservationId) {
        PaidPayment paid = reservations.findSuccessfulPayment(reservationId).orElse(null);
        if (paid != null) {
            // The key stops Stripe from refunding the same payment twice if the request is retried.
            payments.refund(paid.stripePaymentIntentId(), "refund-" + paid.stripePaymentIntentId());
            reservations.markPaymentRefunded(paid.id());
        }
        return paid;
    }
}
