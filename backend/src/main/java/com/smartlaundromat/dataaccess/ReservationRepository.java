package com.smartlaundromat.dataaccess;

import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import com.smartlaundromat.model.Order;
import com.smartlaundromat.model.Reservation;
import com.smartlaundromat.model.Reservation.Payment;
import com.smartlaundromat.model.Reservation.PaymentStatus;
import com.smartlaundromat.model.Reservation.Status;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

// Database access for reservations and their payments.
@Repository
public class ReservationRepository {
    private final JdbcClient database;

    // Spring supplies the database connection.
    public ReservationRepository(JdbcClient database) {
        this.database = database;
    }

    // The customer's reservations with their latest payment. Bookings whose payment failed are hidden.
    // LEFT JOIN LATERAL picks the newest payment for each reservation.
    // A reservation with no payment gets the unpaid placeholder.
    public List<Reservation> findForCustomer(String email, Payment unpaidPayment) {
        return database.sql("""
                SELECT r.id, r.machine, r.starts_at, r.ends_at, r.status, r.order_id,
                       p.amount_cents, p.currency, p.status AS payment_status
                FROM reservations r
                JOIN customers c ON r.customer_id = c.id
                LEFT JOIN LATERAL (
                    SELECT amount_cents, currency, status
                    FROM reservation_payments
                    WHERE reservation_id = r.id
                    ORDER BY id DESC
                    LIMIT 1
                ) p ON TRUE
                WHERE c.email = :email AND r.status <> 'Payment Failed'
                ORDER BY r.starts_at DESC, r.id DESC
                """)
                .param("email", email)
                .query((row, index) -> {
                    String paymentStatus = row.getString("payment_status");
                    Payment payment = paymentStatus == null
                            ? unpaidPayment
                            : new Payment(row.getInt("amount_cents"), row.getString("currency"),
                                    PaymentStatus.valueOf(paymentStatus));
                    return new Reservation(
                            row.getLong("id"),
                            row.getString("machine"),
                            row.getObject("starts_at", OffsetDateTime.class),
                            row.getObject("ends_at", OffsetDateTime.class),
                            row.getString("status"),
                            payment,
                            row.getObject("order_id") == null ? null : Order.number(row.getLong("order_id")));
                })
                .list();
    }

    // Tries to book the time slot as one line of an order, keeping the price and tax charged.
    // The database's no-overlap rule stops two bookings for the same machine and time,
    // in which case this returns empty.
    // The new row starts as Confirmed. The payment comes after it.
    // ON CONFLICT DO NOTHING means a clash returns no row instead of an error.
    public Optional<ReservedSlot> claimSlot(long customerId, long machineId, String machineName,
            OffsetDateTime startsAt, OffsetDateTime endsAt, long orderId, int priceCents, int taxCents) {
        return database.sql("""
                INSERT INTO reservations
                    (customer_id, machine, machine_id, starts_at, ends_at, status, order_id, price_cents, tax_cents)
                VALUES
                    (:customerId, :machine, :machineId, :startsAt, :endsAt, 'Confirmed', :orderId, :price, :tax)
                ON CONFLICT ON CONSTRAINT reservations_no_overlap DO NOTHING
                RETURNING id, machine, starts_at, ends_at, status
                """)
                .param("customerId", customerId)
                .param("machine", machineName)
                .param("machineId", machineId)
                .param("startsAt", startsAt)
                .param("endsAt", endsAt)
                .param("orderId", orderId)
                .param("price", priceCents)
                .param("tax", taxCents)
                .query(ReservedSlot.class)
                .optional();
    }

    // True if a confirmed reservation already holds any part of this slot on the machine.
    public boolean isBooked(long machineId, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        return database.sql("""
                SELECT EXISTS (SELECT 1 FROM reservations
                               WHERE machine_id = :machineId AND status = 'Confirmed'
                                 AND tstzrange(starts_at, ends_at, '[)') && tstzrange(:startsAt, :endsAt, '[)'))
                """)
                .param("machineId", machineId)
                .param("startsAt", startsAt)
                .param("endsAt", endsAt)
                .query(Boolean.class)
                .single();
    }

    // Saves a payment attempt for a reservation. With orders, this is the reservation's share
    // (price plus tax) of the order's single Stripe payment, so one line can be refunded alone.
    public void recordPayment(long reservationId, Payment payment, String stripeIntentId) {
        database.sql("""
                INSERT INTO reservation_payments
                    (reservation_id, amount_cents, currency, status, stripe_payment_intent_id)
                VALUES (:reservationId, :amountCents, :currency, :status, :stripeIntentId)
                """)
                .param("reservationId", reservationId)
                .param("amountCents", payment.amountCents())
                .param("currency", payment.currency())
                .param("status", payment.status().name())
                .param("stripeIntentId", stripeIntentId, Types.VARCHAR)
                .update();
    }

    // Moves a reservation from one state to another. The WHERE clause only matches a row that is
    // still in the expected state, so a move that is no longer valid changes nothing.
    // Returns true if the row moved. Callers check Status.canMoveTo first.
    public boolean changeStatus(long reservationId, Status from, Status to) {
        return database.sql("UPDATE reservations SET status = :to WHERE id = :id AND status = :from")
                .param("to", to.label())
                .param("id", reservationId)
                .param("from", from.label())
                .update() == 1;
    }

    // Locks one of the customer's reservations until the transaction ends, so two cancel
    // requests cannot both refund it. Another customer's reservation is never found.
    public Optional<OwnedReservation> lockForCustomer(long reservationId, long customerId) {
        return database.sql("""
                SELECT id, machine, starts_at, ends_at, status
                FROM reservations
                WHERE id = :id AND customer_id = :customerId
                FOR UPDATE
                """)
                .param("id", reservationId)
                .param("customerId", customerId)
                .query(OwnedReservation.class)
                .optional();
    }

    // Locks any customer's reservation until the transaction ends. Only for admins.
    public Optional<LockedReservation> lockById(long reservationId) {
        return database.sql("""
                SELECT id, customer_id, machine, starts_at, ends_at, status
                FROM reservations
                WHERE id = :id
                FOR UPDATE
                """)
                .param("id", reservationId)
                .query(LockedReservation.class)
                .optional();
    }

    // Cancels a machine's confirmed reservations that have not started yet, and returns them.
    // RETURNING gives back the changed rows, so the caller can refund each one.
    public List<CancelledReservation> cancelUpcomingForMachine(long machineId) {
        return database.sql("""
                UPDATE reservations SET status = :cancelled
                WHERE machine_id = :id
                  AND status = :confirmed
                  AND starts_at > CURRENT_TIMESTAMP
                RETURNING id, customer_id, machine
                """)
                .param("cancelled", Status.CANCELLED.label())
                .param("confirmed", Status.CONFIRMED.label())
                .param("id", machineId)
                .query(CancelledReservation.class)
                .list();
    }

    // The successful payment for a reservation, if there is one.
    public Optional<PaidPayment> findSuccessfulPayment(long reservationId) {
        return database.sql("""
                SELECT id, amount_cents, currency, stripe_payment_intent_id
                FROM reservation_payments
                WHERE reservation_id = :reservationId AND status = 'SUCCEEDED'
                """)
                .param("reservationId", reservationId)
                .query(PaidPayment.class)
                .optional();
    }

    // Marks a payment as refunded. Only a SUCCEEDED payment can become REFUNDED.
    public void markPaymentRefunded(long paymentId) {
        database.sql("UPDATE reservation_payments SET status = 'REFUNDED' WHERE id = :id AND status = 'SUCCEEDED'")
                .param("id", paymentId)
                .update();
    }

    // The booking that was just saved.
    public record ReservedSlot(long id, String machine, OffsetDateTime startsAt, OffsetDateTime endsAt,
                               String status) {}

    // One of a customer's reservations, as checked before cancelling.
    public record OwnedReservation(long id, String machine, OffsetDateTime startsAt, OffsetDateTime endsAt,
                                   String status) {}

    // A reservation an admin is about to cancel, with its customer.
    public record LockedReservation(long id, long customerId, String machine, OffsetDateTime startsAt,
                                    OffsetDateTime endsAt, String status) {}

    // A reservation that was just cancelled.
    public record CancelledReservation(long id, long customerId, String machine) {}

    // A payment that can be refunded.
    public record PaidPayment(long id, int amountCents, String currency, String stripePaymentIntentId) {}
}
