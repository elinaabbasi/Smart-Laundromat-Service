package com.smartlaundromat.business;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

import com.smartlaundromat.business.ApplicationException.Reason;
import com.smartlaundromat.dataaccess.AccountRepository;
import com.smartlaundromat.dataaccess.AccountRepository.CheckoutCustomer;
import com.smartlaundromat.dataaccess.CartRepository;
import com.smartlaundromat.dataaccess.CartRepository.StoredItem;
import com.smartlaundromat.dataaccess.MachineRepository;
import com.smartlaundromat.dataaccess.OrderRepository;
import com.smartlaundromat.dataaccess.ReservationRepository;
import com.smartlaundromat.dataaccess.ReservationRepository.ReservedSlot;
import com.smartlaundromat.model.Machine.Details;
import com.smartlaundromat.model.Order;
import com.smartlaundromat.model.Order.Line;
import com.smartlaundromat.model.Reservation.Payment;
import com.smartlaundromat.model.Reservation.PaymentStatus;
import com.smartlaundromat.model.Reservation.Status;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Checkout and orders (lecture 7). Checkout turns the cart into an order, books every slot and
// takes one Stripe payment for the total, all in one transaction.
@Service
public class OrderService {
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final DateTimeFormatter SLOT_TIME =
            DateTimeFormatter.ofPattern("MMM d 'at' h:mm a").withZone(ZoneId.of("America/Toronto"));

    private final AccountRepository accounts;
    private final CartRepository carts;
    private final MachineRepository machines;
    private final ReservationRepository reservations;
    private final OrderRepository orders;
    private final ApplicationEventPublisher events;
    private final PaymentGateway payments;

    public OrderService(AccountRepository accounts, CartRepository carts, MachineRepository machines,
            ReservationRepository reservations, OrderRepository orders, ApplicationEventPublisher events,
            PaymentGateway payments) {
        this.accounts = accounts;
        this.carts = carts;
        this.machines = machines;
        this.reservations = reservations;
        this.orders = orders;
        this.events = events;
        this.payments = payments;
    }

    // The customer's paid orders, newest first.
    @Transactional(readOnly = true)
    public List<Order> listForCustomer(String email) {
        return orders.findPaidForCustomer(email);
    }

    // Checks out the cart. The cart is checked again here, because things may have changed since
    // each slot was added: a machine may be out of service, a slot taken, or a time passed.
    // Returns the paid order, or empty if the card was declined. A declined order is still saved
    // (as PAYMENT_FAILED) and the cart is kept so the customer can try another card.
    @Transactional
    public Optional<Order> checkout(String email, String testPaymentMethod) {
        // Only the two Stripe test cards are accepted. A real card is never used.
        if (!"pm_card_visa".equals(testPaymentMethod) && !"pm_card_visa_chargeDeclined".equals(testPaymentMethod)) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Choose a Stripe test payment method.");
        }

        // Lock the account and the cart until checkout finishes, so the same cart cannot be
        // checked out twice at once.
        CheckoutCustomer account = accounts.lockForCheckout(email);
        carts.lockCart(account.id());
        List<StoredItem> items = carts.findItems(account.id());
        if (items.isEmpty()) {
            // 409, not 400: the usual cause is that the same cart was just checked out in another tab.
            throw new ApplicationException(Reason.CONFLICT, "Your cart is empty.");
        }

        // Lock each machine once, in id order so two checkouts cannot deadlock, and check it.
        TreeMap<Long, Details> lockedMachines = new TreeMap<>();
        for (StoredItem item : items) lockedMachines.put(item.machineId(), null);
        for (Long machineId : lockedMachines.keySet()) {
            lockedMachines.put(machineId, machines.lockForCheckout(machineId)
                    .orElseThrow(MachineService::machineNotFound));
        }
        for (StoredItem item : items) {
            Details machine = lockedMachines.get(item.machineId());
            if (!item.startsAt().toInstant().isAfter(Instant.now())) {
                throw cartProblem(item, "has already started");
            }
            if (!machine.active() || !machine.status().equals("AVAILABLE")) {
                throw cartProblem(item, "is no longer available");
            }
        }

        // Work out every price on the server from the current rates, then the order totals.
        int subtotal = 0;
        int tax = 0;
        int[] prices = new int[items.size()];
        int[] taxes = new int[items.size()];
        for (int i = 0; i < items.size(); i++) {
            StoredItem item = items.get(i);
            prices[i] = Prices.priceCents(lockedMachines.get(item.machineId()).type(),
                    Prices.blocks(item.startsAt().toInstant(), item.endsAt().toInstant()));
            taxes[i] = Prices.taxCents(prices[i]);
            subtotal += prices[i];
            tax += taxes[i];
        }
        String currency = Prices.PRICING.currency();
        long orderId = orders.create(account.id(), subtotal, tax, currency);

        // Claim every slot before charging. The database rejects a slot someone else booked;
        // the exception then rolls back the whole order, so nothing is half booked.
        List<ReservedSlot> slots = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            StoredItem item = items.get(i);
            slots.add(reservations.claimSlot(account.id(), item.machineId(), item.machine(),
                            item.startsAt(), item.endsAt(), orderId, prices[i], taxes[i])
                    .orElseThrow(() -> cartProblem(item, "was just booked by someone else")));
        }

        // One Stripe payment for the whole order. Retrying the same checkout after a timeout
        // sends the same idempotency key, so Stripe does not charge twice.
        // The key is built from the cart item ids, not the machines and times: after a booking is
        // cancelled, adding the same slot again makes a new cart item and so a new key. Otherwise
        // Stripe would replay the old, refunded payment (it keeps keys for 24 hours) and the new
        // booking would never be charged.
        StringBuilder checkout = new StringBuilder("laundromat-order:" + account.id() + ":items");
        for (StoredItem item : items) {
            checkout.append(':').append(item.id());
        }
        checkout.append(':').append(subtotal + tax).append(':').append(currency).append(':').append(testPaymentMethod);
        PaymentGateway.Result result = payments.pay(testPaymentMethod, subtotal + tax, currency,
                idempotencyKey(checkout.toString()), getStripeCustomerId(account));

        // Record each reservation's share of the payment, so one can be refunded on its own later.
        PaymentStatus paymentStatus = result.paid() ? PaymentStatus.SUCCEEDED : PaymentStatus.FAILED;
        for (int i = 0; i < slots.size(); i++) {
            reservations.recordPayment(slots.get(i).id(),
                    new Payment(prices[i] + taxes[i], currency, paymentStatus), result.intentId());
        }

        if (!result.paid()) {
            // Declined: every reservation moves to Payment Failed, which frees the slots.
            for (ReservedSlot slot : slots) {
                reservations.changeStatus(slot.id(), Status.CONFIRMED, Status.PAYMENT_FAILED);
            }
            orders.changeStatus(orderId, Order.Status.PENDING_PAYMENT, Order.Status.PAYMENT_FAILED,
                    result.intentId());
            log.warn("Order {} not placed: payment declined for {} cents", orderId, subtotal + tax);
            // Return normally so the transaction commits the failed attempt. The cart is kept.
            return Optional.empty();
        }

        orders.changeStatus(orderId, Order.Status.PENDING_PAYMENT, Order.Status.PAID, result.intentId());
        carts.clear(account.id());
        log.info("Order {} paid: customer {}, {} reservation(s), {} cents",
                orderId, account.id(), slots.size(), subtotal + tax);
        // Announce each booking. NotificationListener saves the notifications.
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < slots.size(); i++) {
            ReservedSlot slot = slots.get(i);
            events.publishEvent(new ReservationConfirmed(account.id(), slot.id(), slot.machine()));
            lines.add(new Line(slot.id(), slot.machine(), slot.startsAt(), slot.endsAt(), slot.status(),
                    prices[i], taxes[i], PaymentStatus.SUCCEEDED.name()));
        }
        return Optional.of(new Order(orderId, Order.number(orderId), Order.Status.PAID.name(),
                java.time.OffsetDateTime.now(), subtotal, tax, subtotal + tax, currency, lines));
    }

    // A 409 that names the cart item, so the customer knows which one to remove.
    private static ApplicationException cartProblem(StoredItem item, String problem) {
        return new ApplicationException(Reason.CONFLICT, item.machine() + " on "
                + SLOT_TIME.format(item.startsAt()) + " " + problem + ". Remove it from your cart and try again.");
    }

    // Each customer is created in Stripe once. The id is saved for later checkouts.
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
