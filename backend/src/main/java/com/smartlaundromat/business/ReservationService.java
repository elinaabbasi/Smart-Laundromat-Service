package com.smartlaundromat.business;

import java.time.Instant;

import com.smartlaundromat.business.ApplicationException.Reason;
import com.smartlaundromat.model.Reservation;
import com.smartlaundromat.model.Reservation.Page;
import com.smartlaundromat.model.Reservation.Payment;
import com.smartlaundromat.model.Reservation.PaymentStatus;
import com.smartlaundromat.model.Reservation.Pricing;
import com.smartlaundromat.model.Reservation.Status;
import com.smartlaundromat.dataaccess.AccountRepository;
import com.smartlaundromat.dataaccess.AccountRepository.CheckoutCustomer;
import com.smartlaundromat.dataaccess.ReservationRepository;
import com.smartlaundromat.dataaccess.ReservationRepository.OwnedReservation;
import com.smartlaundromat.dataaccess.ReservationRepository.PaidPayment;

import org.springframework.context.ApplicationEventPublisher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Business rules for reservations: listing and cancelling. Booking happens through the cart
// and checkout (CartService and OrderService).
@Service
public class ReservationService {
    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);

    private static final Pricing PRICING = Prices.PRICING;

    private final AccountRepository accounts;
    private final ReservationRepository reservations;
    private final ApplicationEventPublisher events;
    private final Refunds refunds;

    public ReservationService(AccountRepository accounts, ReservationRepository reservations,
            ApplicationEventPublisher events, Refunds refunds) {
        this.accounts = accounts;
        this.reservations = reservations;
        this.events = events;
        this.refunds = refunds;
    }

    // The customer's reservations, plus the pricing rules the page needs.
    public Page listForCustomer(String email) {
        Payment unpaid = new Payment(0, PRICING.currency(), PaymentStatus.UNPAID);
        return new Page(accounts.getName(email), reservations.findForCustomer(email, unpaid), PRICING);
    }

    // The customer cancels one of their own reservations before it starts. A paid reservation is
    // refunded through Stripe. This runs as one transaction: if the refund fails, nothing changes.
    @Transactional
    public Reservation cancelReservation(String email, long reservationId) {
        CheckoutCustomer account = accounts.lockForCheckout(email);
        // Only the owner's reservation is found. Someone else's id looks the same as one that
        // does not exist, so ids cannot be used to discover other customers' bookings.
        OwnedReservation reservation = reservations.lockForCustomer(reservationId, account.id())
                .orElseThrow(() -> new ApplicationException(Reason.NOT_FOUND, "Reservation not found."));

        // The state machine decides whether this move is allowed.
        Status current = Status.fromLabel(reservation.status());
        if (!current.canMoveTo(Status.CANCELLED)) {
            throw new ApplicationException(Reason.CONFLICT,
                    "Only confirmed reservations can be cancelled. This one is " + current.label().toLowerCase() + ".");
        }
        if (!reservation.startsAt().toInstant().isAfter(Instant.now())) {
            throw new ApplicationException(Reason.CONFLICT,
                    "This reservation has already started, so it cannot be cancelled.");
        }

        reservations.changeStatus(reservation.id(), current, Status.CANCELLED);
        PaidPayment paid = refunds.refundIfPaid(reservation.id());
        int refundedCents = paid == null ? 0 : paid.amountCents();
        String currency = paid == null ? PRICING.currency() : paid.currency();

        log.info("Reservation {} cancelled by customer {}, {} cents refunded",
                reservation.id(), account.id(), refundedCents);
        // NotificationListener saves the cancellation notification.
        events.publishEvent(new ReservationCancelled(account.id(), reservation.id(), reservation.machine(),
                refundedCents, paid == null ? null : currency, ReservationCancelled.Reason.CUSTOMER_REQUEST));

        Payment payment = paid == null
                ? new Payment(0, currency, PaymentStatus.UNPAID)
                : new Payment(paid.amountCents(), paid.currency(), PaymentStatus.REFUNDED);
        return new Reservation(reservation.id(), reservation.machine(), reservation.startsAt(),
                reservation.endsAt(), Status.CANCELLED.label(), payment, null);
    }
}
