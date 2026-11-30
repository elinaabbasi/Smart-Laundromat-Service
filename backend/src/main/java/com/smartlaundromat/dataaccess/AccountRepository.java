package com.smartlaundromat.dataaccess;

import java.util.Optional;

import com.smartlaundromat.model.AccountCredentials;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

// Database access for customer accounts.
// Every query uses named parameters, so user input cannot change the SQL.
@Repository
public class AccountRepository {
    private final JdbcClient database;

    // Spring supplies the database connection.
    public AccountRepository(JdbcClient database) {
        this.database = database;
    }

    // Adds a customer. Returns false if the email is already taken.
    // ON CONFLICT DO NOTHING means a duplicate email adds no row.
    public boolean createCustomer(String name, String email, String passwordHash) {
        return database.sql("""
                INSERT INTO customers (name, email, password_hash, role)
                VALUES (:name, :email, :password, 'CUSTOMER')
                ON CONFLICT (email) DO NOTHING
                """)
                .param("name", name)
                .param("email", email)
                .param("password", passwordHash)
                .update() > 0;
    }

    // Looks up the sign-in details for an email.
    public Optional<AccountCredentials> findCredentials(String email) {
        return database.sql("SELECT email, password_hash, role FROM customers WHERE email = :email")
                .param("email", email)
                .query(AccountCredentials.class)
                .optional();
    }

    // The customer's display name.
    public String getName(String email) {
        return database.sql("SELECT name FROM customers WHERE email = :email")
                .param("email", email)
                .query(String.class)
                .single();
    }

    // Reads the customer and locks their row until checkout ends,
    // so two checkouts for the same customer run one after the other.
    public CheckoutCustomer lockForCheckout(String email) {
        return database.sql("""
                SELECT id, name, email, stripe_test_customer_id
                FROM customers
                WHERE email = :email
                FOR NO KEY UPDATE
                """)
                .param("email", email)
                .query(CheckoutCustomer.class)
                .single();
    }

    // Remembers the customer's Stripe test id.
    public void saveStripeCustomerId(long customerId, String stripeId) {
        database.sql("UPDATE customers SET stripe_test_customer_id = :stripeId WHERE id = :id")
                .param("stripeId", stripeId)
                .param("id", customerId)
                .update();
    }

    // The customer details that checkout needs.
    public record CheckoutCustomer(long id, String name, String email, String stripeTestCustomerId) {}
}
