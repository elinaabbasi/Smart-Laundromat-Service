package com.smartlaundromat.dataaccess;

import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

// Database access for shopping carts.
@Repository
public class CartRepository {
    private final JdbcClient database;

    // Spring supplies the database connection.
    public CartRepository(JdbcClient database) {
        this.database = database;
    }

    // The customer's cart id, creating the cart if they have none. The row stays locked until the
    // transaction ends, so two requests cannot change the same cart at the same time.
    public long lockCart(long customerId) {
        return database.sql("""
                INSERT INTO carts (customer_id) VALUES (:customerId)
                ON CONFLICT (customer_id) DO UPDATE SET updated_at = CURRENT_TIMESTAMP
                RETURNING id
                """)
                .param("customerId", customerId)
                .query(Long.class)
                .single();
    }

    // The items in a cart with their machines, in machine and time order.
    // available is worked out now: active machine, status AVAILABLE, in the future, and no
    // confirmed reservation already holds the slot.
    public List<StoredItem> findItems(long customerId) {
        return database.sql("""
                SELECT i.id, i.machine_id, m.name AS machine, m.type AS machine_type,
                       i.starts_at, i.ends_at,
                       (m.active AND m.status = 'AVAILABLE' AND i.starts_at > CURRENT_TIMESTAMP
                        AND NOT EXISTS (
                            SELECT 1 FROM reservations r
                            WHERE r.machine_id = i.machine_id AND r.status = 'Confirmed'
                              AND tstzrange(r.starts_at, r.ends_at, '[)') && tstzrange(i.starts_at, i.ends_at, '[)')
                        )) AS available
                FROM cart_items i
                JOIN carts c ON c.id = i.cart_id
                JOIN machines m ON m.id = i.machine_id
                WHERE c.customer_id = :customerId
                ORDER BY i.machine_id, i.starts_at
                """)
                .param("customerId", customerId)
                .query(StoredItem.class)
                .list();
    }

    // Adds a slot. Returns false if exactly this slot is already in the cart.
    public boolean addItem(long cartId, long machineId, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        return database.sql("""
                INSERT INTO cart_items (cart_id, machine_id, starts_at, ends_at)
                VALUES (:cartId, :machineId, :startsAt, :endsAt)
                ON CONFLICT (cart_id, machine_id, starts_at) DO NOTHING
                """)
                .param("cartId", cartId)
                .param("machineId", machineId)
                .param("startsAt", startsAt)
                .param("endsAt", endsAt)
                .update() == 1;
    }

    // True if the cart has exactly this slot.
    public boolean hasExactItem(long cartId, long machineId, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        return database.sql("""
                SELECT EXISTS (SELECT 1 FROM cart_items
                               WHERE cart_id = :cartId AND machine_id = :machineId
                                 AND starts_at = :startsAt AND ends_at = :endsAt)
                """)
                .param("cartId", cartId)
                .param("machineId", machineId)
                .param("startsAt", startsAt)
                .param("endsAt", endsAt)
                .query(Boolean.class)
                .single();
    }

    // True if another slot in the cart overlaps this one on the same machine.
    public boolean overlapsItem(long cartId, long machineId, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        return database.sql("""
                SELECT EXISTS (SELECT 1 FROM cart_items
                               WHERE cart_id = :cartId AND machine_id = :machineId
                                 AND tstzrange(starts_at, ends_at, '[)') && tstzrange(:startsAt, :endsAt, '[)'))
                """)
                .param("cartId", cartId)
                .param("machineId", machineId)
                .param("startsAt", startsAt)
                .param("endsAt", endsAt)
                .query(Boolean.class)
                .single();
    }

    // How many items the cart has.
    public int countItems(long cartId) {
        return database.sql("SELECT COUNT(*) FROM cart_items WHERE cart_id = :cartId")
                .param("cartId", cartId)
                .query(Integer.class)
                .single();
    }

    // Removes one item, only from this customer's own cart. Returns false if it was not there.
    public boolean removeItem(long customerId, long itemId) {
        return database.sql("""
                DELETE FROM cart_items i USING carts c
                WHERE i.cart_id = c.id AND c.customer_id = :customerId AND i.id = :itemId
                """)
                .param("customerId", customerId)
                .param("itemId", itemId)
                .update() == 1;
    }

    // Empties the customer's cart.
    public void clear(long customerId) {
        database.sql("DELETE FROM cart_items i USING carts c WHERE i.cart_id = c.id AND c.customer_id = :customerId")
                .param("customerId", customerId)
                .update();
    }

    // A cart item as stored, with its machine and whether it can still be booked.
    public record StoredItem(long id, long machineId, String machine, String machineType,
                             OffsetDateTime startsAt, OffsetDateTime endsAt, boolean available) {}
}
