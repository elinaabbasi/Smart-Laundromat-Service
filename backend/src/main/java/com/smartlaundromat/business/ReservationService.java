package com.smartlaundromat.business;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.smartlaundromat.business.ApplicationException.Reason;
import com.smartlaundromat.model.Machine.Details;
import com.smartlaundromat.model.Reservation;
import com.smartlaundromat.model.Reservation.Page;
import com.smartlaundromat.model.Reservation.Payment;
import com.smartlaundromat.model.Reservation.PaymentStatus;
import com.smartlaundromat.model.Reservation.Pricing;
import com.smartlaundromat.model.Reservation.Request;
import com.smartlaundromat.model.Reservation.Status;
import com.smartlaundromat.dataaccess.AccountRepository;
import com.smartlaundromat.dataaccess.AccountRepository.CheckoutCustomer;
import com.smartlaundromat.dataaccess.MachineRepository;
import com.smartlaundromat.dataaccess.ReservationRepository;
import com.smartlaundromat.dataaccess.ReservationRepository.OwnedReservation;
import com.smartlaundromat.dataaccess.ReservationRepository.PaidPayment;
import com.smartlaundromat.dataaccess.ReservationRepository.ReservedSlot;

import org.springframework.context.ApplicationEventPublisher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Business rules for reservations: validation, pricing and checkout.
@Service
public class ReservationService {
    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);

    // Prices are in cents per 30-minute block. A booking can be at most 8 blocks (4 hours).
    private static final Pricing PRICING = new Pricing(
            "CAD", 30, Map.of("WASHER", 500, "DRYER", 300), 8);

    private final AccountRepository accounts;
    private final MachineRepository machines;
    private final ReservationRepository reservations;
    private final ApplicationEventPublisher events;
    private final PaymentGateway payments;
    private final Refunds refunds;

    public ReservationService(AccountRepository accounts, MachineRepository machines,
            ReservationRepository reservations, ApplicationEventPublisher events, PaymentGateway payments,
            Refunds refunds) {
        this.accounts = accounts;
        this.machines = machines;
        this.reservations = reservations;
        this.events = events;
        this.payments = payments;
        this.refunds = refunds;
    }

    // The customer's reservations, plus the pricing rules the page needs.
    public Page listForCustomer(String email) {
        Payment unpaid = new Payment(0, PRICING.currency(), PaymentStatus.UNPAID);
        return new Page(accounts.getName(email), reservations.findForCustomer(email, unpaid), PRICING);
    }

    // Checks the request, books the slot, charges the card and confirms the booking.
    // This runs as one transaction. It returns empty if the payment is declined.
    @Transactional
    public Optional<Reservation> createReservation(String email, Request request) {
        // Reject bad input before touching the database.
        int blocks = validateReservation(request);

        // Lock the account and machine until checkout finishes.
        CheckoutCustomer account = accounts.lockForCheckout(email);
        Details machine = machines.lockForCheckout(request.machineId())
                .orElseThrow(MachineService::machineNotFound);
        // Only an active machine with the status AVAILABLE can be booked.
        if (!machine.active() || !machine.status().equals("AVAILABLE")) {
            throw new ApplicationException(Reason.CONFLICT, "This machine is currently unavailable.");
        }

        // Price = number of 30-minute blocks x the rate for this machine type.
        int amountCents = blocks * PRICING.blockRatesCents().get(machine.type());
        String currency = PRICING.currency();

        // Claim the time slot before charging. The database rejects overlapping bookings.
        ReservedSlot slot = reservations.claimSlot(account.id(), machine.id(), machine.name(),
                        request.startsAt().atOffset(ZoneOffset.UTC), request.endsAt().atOffset(ZoneOffset.UTC))
                .orElseThrow(() -> new ApplicationException(
                        Reason.CONFLICT, "This machine is already booked for the selected time."));

        // Make sure this customer exists in Stripe.
        String stripeCustomerId = getStripeCustomerId(account);

        // Retrying the same checkout after a timeout reuses the same Stripe request.
        String checkout = "laundromat:" + account.id() + ":" + machine.id() + ":"
                + slot.startsAt().toInstant() + ":" + slot.endsAt().toInstant() + ":"
                + amountCents + ":" + currency + ":" + request.testPaymentMethod();
        // Charge the Stripe test card.
        PaymentGateway.Result result = payments.pay(
                request.testPaymentMethod(), amountCents, currency, idempotencyKey(checkout), stripeCustomerId);
        // Save the payment attempt, whether it worked or not.
        Payment payment = new Payment(amountCents, currency,
                result.paid() ? PaymentStatus.SUCCEEDED : PaymentStatus.FAILED);
        reservations.recordPayment(slot.id(), payment, result.intentId());
        if (!result.paid()) {
            // A declined card moves the booking from Confirmed to Payment Failed, which frees the slot.
            reservations.changeStatus(slot.id(), Status.CONFIRMED, Status.PAYMENT_FAILED);
            log.warn("Reservation {} not booked: payment declined for machine {}, {} cents",
                    slot.id(), machine.id(), amountCents);
            // Return normally so the transaction commits the failed payment attempt.
            return Optional.empty();
        }

        log.info("Reservation {} confirmed: customer {}, machine {}, {} block(s), {} cents",
                slot.id(), account.id(), machine.id(), blocks, amountCents);
        // Announce the event. NotificationListener saves the notification.
        events.publishEvent(new ReservationConfirmed(account.id(), slot.id(), slot.machine()));

        return Optional.of(new Reservation(
                slot.id(), slot.machine(), slot.startsAt(), slot.endsAt(), slot.status(), payment));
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
                reservation.endsAt(), Status.CANCELLED.label(), payment);
    }

    // Checks the times, length and test card. Returns the number of 30-minute blocks.
    private static int validateReservation(Request request) {
        // All three fields are required.
        if (request.machineId() == null || request.startsAt() == null || request.endsAt() == null) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Machine and reservation times are required.");
        }
        // The booking must start in the future and end after it starts.
        if (!request.startsAt().isAfter(Instant.now()) || !request.endsAt().isAfter(request.startsAt())) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Choose a future start time and a valid end time.");
        }

        // The length must be a whole number of 30-minute blocks.
        long blockSeconds = PRICING.blockMinutes() * 60L;
        Duration duration = Duration.between(request.startsAt(), request.endsAt());
        if (duration.getNano() != 0 || duration.getSeconds() % blockSeconds != 0) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Choose a duration in 30-minute increments.");
        }
        long blocks = duration.getSeconds() / blockSeconds;
        // A booking can be at most four hours.
        if (blocks > PRICING.maxBlocks()) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Reservations can be up to four hours.");
        }
        // Only the two Stripe test cards are accepted. A real card is never used.
        if (!"pm_card_visa".equals(request.testPaymentMethod())
                && !"pm_card_visa_chargeDeclined".equals(request.testPaymentMethod())) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Choose a Stripe test payment method.");
        }
        return (int) blocks;
    }

    // Each customer is created in Stripe once. The id is saved for later bookings.
    private String getStripeCustomerId(CheckoutCustomer account) {
        if (account.stripeTestCustomerId() != null) {
            return account.stripeTestCustomerId();
        }

        String customerKey = "laundromat-customer:" + account.id() + ":" + account.email();
        String stripeCustomerId = payments.createCustomer(account.name(), account.email(), idempotencyKey(customerKey));
        accounts.saveStripeCustomerId(account.id(), stripeCustomerId);
        return stripeCustomerId;
    }

    // The same input always gives the same key, so a retried request is not charged twice.
    private static String idempotencyKey(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
