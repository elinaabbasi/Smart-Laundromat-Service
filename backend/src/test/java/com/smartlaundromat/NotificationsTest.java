package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.smartlaundromat.business.ReservationCancelled;
import com.smartlaundromat.business.ReservationConfirmed;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

// Tests for UC6: notifications that are created when events happen.
@DisplayName("UC6: Notifications")
class NotificationsTest extends ApiTest {
    static final String CUSTOMER = "notified@example.com";

    // Lets a test publish an event directly, without making a reservation.
    @Autowired
    ApplicationEventPublisher events;

    long customerId;
    long washer;

    // Runs before each test: adds a customer and a washer.
    @BeforeEach
    void setUp() {
        customerId = addCustomer(CUSTOMER);
        washer = addMachine("Test Washer Notify", "WASHER", "AVAILABLE");
    }

    @Test
    @DisplayName("UC6-01: A paid and confirmed reservation creates a confirmation notification")
    void confirmationNotification() throws Exception {
        Instant start = tomorrow();
        reserve(CUSTOMER, washer, start, start.plus(30, ChronoUnit.MINUTES)).andExpect(status().isCreated());

        api.perform(get("/api/notifications").with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].message", startsWith("Reservation confirmed: Test Washer Notify")))
                .andExpect(jsonPath("$[0].createdAt").exists());
    }

    @Test
    @DisplayName("UC6-02: A declined payment doesn't create a notification")
    void noNotificationForDeclinedPayment() throws Exception {
        Instant start = tomorrow();
        reserve(CUSTOMER, washer, start, start.plus(30, ChronoUnit.MINUTES), DECLINED_CARD)
                .andExpect(status().isPaymentRequired());

        api.perform(get("/api/notifications").with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    @DisplayName("UC6-03: Customers only see their own notifications")
    void customersOnlySeeTheirOwnNotifications() throws Exception {
        String other = "not.notified@example.com";
        addCustomer(other);
        Instant start = tomorrow();
        reserve(other, washer, start, start.plus(30, ChronoUnit.MINUTES)).andExpect(status().isCreated());

        api.perform(get("/api/notifications").with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].message", not(hasItem(startsWith("Reservation confirmed: Test Washer Notify")))));
    }

    @Test
    @DisplayName("UC6-04: Notifications return 401 when signed out and 403 for admins")
    void notificationAccess() throws Exception {
        api.perform(get("/api/notifications")).andExpect(status().isUnauthorized());
        api.perform(get("/api/notifications").with(user("admin@example.com").roles("ADMIN")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("UC6-05: Publishing a ReservationConfirmed event creates a confirmation notification")
    void confirmedEventCreatesNotification() throws Exception {
        events.publishEvent(new ReservationConfirmed(customerId, 123, "Test Washer Notify"));

        api.perform(get("/api/notifications").with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].message")
                        .value("Reservation confirmed: Test Washer Notify (reservation #123)."));
    }

    @Test
    @DisplayName("UC6-06: A ReservationCancelled event creates a cancellation notification, mentioning a refund only if there was one")
    void cancelledEventCreatesNotification() {
        events.publishEvent(new ReservationCancelled(customerId, 7, "Test Washer Notify", 500, "CAD",
                ReservationCancelled.Reason.MACHINE_DEACTIVATED));
        events.publishEvent(new ReservationCancelled(customerId, 8, "Test Washer Notify", 0, null,
                ReservationCancelled.Reason.MACHINE_DEACTIVATED));

        List<String> messages = database.sql("SELECT message FROM notifications WHERE customer_id = :id")
                .param("id", customerId)
                .query(String.class)
                .list();

        assertThat(messages).hasSize(2);
        assertThat(messages).anyMatch(m -> m.startsWith("Reservation cancelled:")
                && m.contains("$5.00 CAD has been refunded"));
        assertThat(messages).anyMatch(m -> m.startsWith("Reservation cancelled:") && !m.contains("refunded"));
    }
}