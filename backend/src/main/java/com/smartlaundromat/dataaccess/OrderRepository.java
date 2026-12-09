package com.smartlaundromat.dataaccess;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.smartlaundromat.model.Order;
import com.smartlaundromat.model.Order.Line;
import com.smartlaundromat.model.Order.Status;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

// Database access for orders.
@Repository
public class OrderRepository {
    private final JdbcClient database;

    // Spring supplies the database connection.
    public OrderRepository(JdbcClient database) {
        this.database = database;
    }

    // Creates an order waiting for payment, with the totals worked out at checkout. Returns its id.
    public long create(long customerId, int subtotalCents, int taxCents, String currency) {
        return database.sql("""
                INSERT INTO orders (customer_id, status, subtotal_cents, tax_cents, total_cents, currency)
                VALUES (:customerId, 'PENDING_PAYMENT', :subtotal, :tax, :subtotal + :tax, :currency)
                RETURNING id
                """)
                .param("customerId", customerId)
                .param("subtotal", subtotalCents)
                .param("tax", taxCents)
                .param("currency", currency)
                .query(Long.class)
                .single();
    }

    // Moves an order from one state to another and saves the Stripe payment id.
    // Only matches an order still in the expected state. Callers check Status.canMoveTo first.
    public boolean changeStatus(long orderId, Status from, Status to, String stripeIntentId) {
        return database.sql("""
                UPDATE orders SET status = :to, stripe_payment_intent_id = :intent
                WHERE id = :id AND status = :from
                """)
                .param("to", to.name())
                .param("intent", stripeIntentId)
                .param("id", orderId)
                .param("from", from.name())
                .update() == 1;
    }

    // The customer's paid orders, newest first, each with its reservations and their latest payment.
    // One query for all of them, grouped here, so there is no query per order.
    public List<Order> findPaidForCustomer(String email) {
        Map<Long, Order> orders = new LinkedHashMap<>();
        database.sql("""
                SELECT o.id, o.status, o.created_at, o.subtotal_cents, o.tax_cents, o.total_cents, o.currency,
                       r.id AS reservation_id, r.machine, r.starts_at, r.ends_at, r.status AS reservation_status,
                       r.price_cents, r.tax_cents AS line_tax_cents, p.status AS payment_status
                FROM orders o
                JOIN customers c ON c.id = o.customer_id
                JOIN reservations r ON r.order_id = o.id
                LEFT JOIN LATERAL (
                    SELECT status FROM reservation_payments
                    WHERE reservation_id = r.id ORDER BY id DESC LIMIT 1
                ) p ON TRUE
                WHERE c.email = :email AND o.status = 'PAID'
                ORDER BY o.created_at DESC, o.id DESC, r.machine_id, r.starts_at
                """)
                .param("email", email)
                .query(row -> {
                    long id = row.getLong("id");
                    Order order = orders.get(id);
                    if (order == null) {
                        order = new Order(id, Order.number(id), row.getString("status"),
                                row.getObject("created_at", OffsetDateTime.class),
                                row.getInt("subtotal_cents"), row.getInt("tax_cents"),
                                row.getInt("total_cents"), row.getString("currency"), new ArrayList<>());
                        orders.put(id, order);
                    }
                    order.lines().add(new Line(row.getLong("reservation_id"), row.getString("machine"),
                            row.getObject("starts_at", OffsetDateTime.class),
                            row.getObject("ends_at", OffsetDateTime.class),
                            row.getString("reservation_status"), row.getInt("price_cents"),
                            row.getInt("line_tax_cents"), row.getString("payment_status")));
                });
        return List.copyOf(orders.values());
    }
}
