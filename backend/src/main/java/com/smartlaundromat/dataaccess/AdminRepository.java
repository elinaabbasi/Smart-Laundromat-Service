package com.smartlaundromat.dataaccess;

import java.util.List;

import com.smartlaundromat.model.AdminDashboardView.AdminCustomer;
import com.smartlaundromat.model.AdminDashboardView.AdminPayment;
import com.smartlaundromat.model.AdminDashboardView.AdminReservation;
import com.smartlaundromat.model.AdminDashboardView.Summary;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

// Database access for the admin dashboard.
@Repository
public class AdminRepository {
    private final JdbcClient database;

    // Spring supplies the database connection.
    public AdminRepository(JdbcClient database) {
        this.database = database;
    }

    // Every reservation with its customer, newest first.
    public List<AdminReservation> findReservations() {
        return database.sql("""
                SELECT r.id, r.machine, r.starts_at, r.ends_at, r.status,
                       c.name AS customer_name, c.email AS customer_email
                FROM reservations r
                JOIN customers c ON r.customer_id = c.id
                ORDER BY r.starts_at DESC, r.id DESC
                """)
                .query(AdminReservation.class)
                .list();
    }

    // Every payment attempt, newest first.
    public List<AdminPayment> findPayments() {
        return database.sql("""
                SELECT id, reservation_id, amount_cents, currency, status, attempted_at
                FROM reservation_payments
                ORDER BY attempted_at DESC, id DESC
                """)
                .query(AdminPayment.class)
                .list();
    }

    // Every account, customers first, then by name.
    public List<AdminCustomer> findCustomers() {
        return database.sql("""
                SELECT id, name, email, role, active
                FROM customers
                ORDER BY role = 'ADMIN', name, id
                """)
                .query(AdminCustomer.class)
                .list();
    }

    // Counts for the summary. Reservations whose payment failed are not counted.
    public Summary getSummary() {
        return database.sql("""
                SELECT (SELECT COUNT(*) FROM machines) AS machines,
                       (SELECT COUNT(*) FROM reservations
                        WHERE status <> 'Payment Failed') AS reservations,
                       (SELECT COUNT(*) FROM reservation_payments
                        WHERE status = 'SUCCEEDED') AS completed_payments
                """)
                .query(Summary.class)
                .single();
    }
}
