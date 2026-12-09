package com.smartlaundromat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.smartlaundromat.business.PaymentGateway;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// Shared setup for every API test.
// Each test runs inside a transaction that is rolled back at the end,
// so tests never leave data behind in the database.
// Stripe is replaced with a fake so tests don't need a Stripe key or internet access.
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
abstract class ApiTest {
    // The password every test account is created with.
    static final String PASSWORD = "password123";
    // The Stripe test card that is always declined.
    static final String DECLINED_CARD = "pm_card_visa_chargeDeclined";

    // Sends fake HTTP requests to the app without starting a real server.
    @Autowired
    MockMvc api;

    // Lets the tests read and write the database directly.
    @Autowired
    JdbcClient database;

    // Hashes passwords the same way the app does.
    @Autowired
    PasswordEncoder passwords;

    // Stripe is replaced by a fake, set up in fakeStripe below.
    @MockitoBean
    PaymentGateway stripe;

    // Runs before each test: the fake Stripe approves the normal test card and declines the declined one.
    @BeforeEach
    void fakeStripe() {
        when(stripe.createCustomer(any(), any(), any())).thenReturn("cus_test");
        when(stripe.pay(eq("pm_card_visa"), anyInt(), any(), any(), any()))
                .thenReturn(new PaymentGateway.Result(true, "pi_test_paid"));
        when(stripe.pay(eq(DECLINED_CARD), anyInt(), any(), any(), any()))
                .thenReturn(new PaymentGateway.Result(false, "pi_test_declined"));
    }

    // Test helpers that add data straight to the database.
    // Adds an account with the given role and returns its id.
    long addAccount(String name, String email, String role) {
        return database.sql("""
                INSERT INTO customers (name, email, password_hash, role)
                VALUES (:name, :email, :password, :role)
                RETURNING id
                """)
                .param("name", name)
                .param("email", email)
                .param("password", passwords.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single();
    }

    // Adds a customer account and returns its id.
    long addCustomer(String email) {
        return addAccount("Test Customer", email, "CUSTOMER");
    }

    // Adds a machine and returns its id.
    long addMachine(String name, String type, String status) {
        return database.sql("""
                INSERT INTO machines (name, type, status)
                VALUES (:name, :type, :status)
                RETURNING id
                """)
                .param("name", name)
                .param("type", type)
                .param("status", status)
                .query(Long.class)
                .single();
    }

    // A start time tomorrow on the hour, so it is always in the future and on a 30-minute block.
    static Instant tomorrow() {
        return Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS);
    }

    // Adds a machine and time slot to this customer's cart.
    ResultActions addToCart(String email, long machineId, Instant startsAt, Instant endsAt) throws Exception {
        String body = """
                {"machineId": %d, "startsAt": "%s", "endsAt": "%s"}
                """.formatted(machineId, startsAt, endsAt);
        return api.perform(post("/api/cart/items")
                .with(user(email).roles("CUSTOMER"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    // Checks out this customer's cart, paying with the given Stripe test card.
    ResultActions checkout(String email, String card) throws Exception {
        return api.perform(post("/api/cart/checkout")
                .with(user(email).roles("CUSTOMER"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"testPaymentMethod": "%s"}
                        """.formatted(card)));
    }

    // Books one machine the way a customer does: add it to the cart, then check out.
    // If adding fails, that answer is returned and checkout is not tried.
    ResultActions reserve(String email, long machineId, Instant startsAt, Instant endsAt, String card)
            throws Exception {
        ResultActions added = addToCart(email, machineId, startsAt, endsAt);
        if (added.andReturn().getResponse().getStatus() >= 400) {
            return added;
        }
        return checkout(email, card);
    }

    // The same, with the test card that is approved.
    ResultActions reserve(String email, long machineId, Instant startsAt, Instant endsAt) throws Exception {
        return reserve(email, machineId, startsAt, endsAt, "pm_card_visa");
    }
}
