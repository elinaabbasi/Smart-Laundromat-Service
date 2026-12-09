package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.jayway.jsonpath.JsonPath;
import com.smartlaundromat.business.ApplicationException;
import com.smartlaundromat.business.ApplicationException.Reason;
import com.smartlaundromat.model.Reservation.Status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// Tests for customers cancelling their own reservations, and the reservation state machine.
@DisplayName("Reservation cancellation and states")
class ReservationCancelTest extends ApiTest {
    private static final String CUSTOMER = "cancel.customer@example.com";
    private static final String OTHER = "cancel.other@example.com";

    private long machine;

    @BeforeEach
    void setup() {
        addCustomer(CUSTOMER);
        addCustomer(OTHER);
        machine = addMachine("Cancel Washer", "WASHER", "AVAILABLE");
    }

    // Books one hour tomorrow and returns the reservation id.
    private long book(String email) throws Exception {
        String body = reserve(email, machine, tomorrow(), tomorrow().plus(1, ChronoUnit.HOURS))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.lines[0].reservationId")).longValue();
    }

    private ResultActions cancel(String email, long id) throws Exception {
        return api.perform(post("/api/reservations/{id}/cancel", id)
                .with(user(email).roles("CUSTOMER"))
                .with(csrf()));
    }

    private String reservationStatus(long id) {
        return database.sql("SELECT status FROM reservations WHERE id = :id").param("id", id)
                .query(String.class).single();
    }

    private String paymentStatus(long id) {
        return database.sql("SELECT status FROM reservation_payments WHERE reservation_id = :id ORDER BY id DESC LIMIT 1")
                .param("id", id).query(String.class).single();
    }

    @Test
    @DisplayName("CAN-01: A customer cancels an upcoming paid reservation, is refunded and notified")
    void cancelRefundsAndNotifies() throws Exception {
        long id = book(CUSTOMER);

        cancel(CUSTOMER, id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("Cancelled"))
                .andExpect(jsonPath("$.payment.status").value("REFUNDED"))
                .andExpect(jsonPath("$.payment.amountCents").value(1130));

        assertThat(reservationStatus(id)).isEqualTo("Cancelled");
        assertThat(paymentStatus(id)).isEqualTo("REFUNDED");
        verify(stripe).refund("pi_test_paid", 1130, "refund-pi_test_paid-" + id);
        api.perform(get("/api/notifications").with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(jsonPath("$[0].message", containsString("at your request")))
                .andExpect(jsonPath("$[0].message", containsString("$11.30 CAD has been refunded")));
    }

    @Test
    @DisplayName("CAN-02: The cancelled time slot can be booked again")
    void cancelledSlotIsFree() throws Exception {
        long id = book(CUSTOMER);
        cancel(CUSTOMER, id).andExpect(status().isOk());

        reserve(OTHER, machine, tomorrow(), tomorrow().plus(1, ChronoUnit.HOURS)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("CAN-03: Another customer's reservation looks not found and is left unchanged")
    void otherCustomersReservationIsNotFound() throws Exception {
        long id = book(CUSTOMER);

        cancel(OTHER, id).andExpect(status().isNotFound());
        cancel(OTHER, 999_999_999L).andExpect(status().isNotFound());

        assertThat(reservationStatus(id)).isEqualTo("Confirmed");
        verify(stripe, never()).refund(any(), anyInt(), any());
    }

    @Test
    @DisplayName("CAN-04: A cancelled reservation cannot be cancelled again or refunded twice")
    void cannotCancelTwice() throws Exception {
        long id = book(CUSTOMER);
        cancel(CUSTOMER, id).andExpect(status().isOk());

        cancel(CUSTOMER, id)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Only confirmed reservations can be cancelled. This one is cancelled."));
        verify(stripe).refund(any(), anyInt(), any());
    }

    @Test
    @DisplayName("CAN-05: A reservation that has already started cannot be cancelled")
    void startedReservationCannotBeCancelled() throws Exception {
        long id = book(CUSTOMER);
        // Move the booking into the past, as if it had started.
        database.sql("""
                UPDATE reservations SET starts_at = :start, ends_at = :end WHERE id = :id
                """)
                .param("start", java.sql.Timestamp.from(Instant.now().minus(1, ChronoUnit.HOURS)))
                .param("end", java.sql.Timestamp.from(Instant.now().plus(1, ChronoUnit.HOURS)))
                .param("id", id)
                .update();

        cancel(CUSTOMER, id)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("This reservation has already started, so it cannot be cancelled."));
        assertThat(reservationStatus(id)).isEqualTo("Confirmed");
    }

    @Test
    @DisplayName("CAN-06: If Stripe cannot refund, the whole cancel is rolled back and the answer is 502")
    // Runs outside the test transaction so the service's own transaction really commits or rolls back.
    // The data it makes is committed, so it is deleted at the end.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void failedRefundChangesNothing() throws Exception {
        try {
            long id = book(CUSTOMER);
            doThrow(new ApplicationException(Reason.PAYMENT_PROVIDER_ERROR, "Stripe is unavailable."))
                    .when(stripe).refund(any(), anyInt(), any());

            cancel(CUSTOMER, id).andExpect(status().isBadGateway());

            assertThat(reservationStatus(id)).isEqualTo("Confirmed");
            assertThat(paymentStatus(id)).isEqualTo("SUCCEEDED");
            // No cancellation notification was saved either, only the booking confirmation.
            int notifications = database.sql("""
                    SELECT count(*) FROM notifications n JOIN customers c ON c.id = n.customer_id
                    WHERE c.email = :email
                    """).param("email", CUSTOMER).query(Integer.class).single();
            assertThat(notifications).isEqualTo(1);
        } finally {
            deleteCommittedData();
        }
    }

    // Removes what the non-transactional test committed.
    private void deleteCommittedData() {
        database.sql("""
                DELETE FROM reservation_payments WHERE reservation_id IN
                    (SELECT id FROM reservations WHERE machine_id = :machine)
                """).param("machine", machine).update();
        database.sql("DELETE FROM reservations WHERE machine_id = :machine").param("machine", machine).update();
        database.sql("""
                DELETE FROM orders WHERE customer_id IN (SELECT id FROM customers WHERE email IN (:a, :b))
                """).param("a", CUSTOMER).param("b", OTHER).update();
        database.sql("""
                DELETE FROM notifications WHERE customer_id IN
                    (SELECT id FROM customers WHERE email IN (:a, :b))
                """).param("a", CUSTOMER).param("b", OTHER).update();
        database.sql("DELETE FROM customers WHERE email IN (:a, :b)").param("a", CUSTOMER).param("b", OTHER).update();
        database.sql("DELETE FROM machines WHERE id = :machine").param("machine", machine).update();
    }

    @Test
    @DisplayName("CAN-07: Only customers can cancel, and only with a CSRF token")
    void onlyCustomersWithCsrf() throws Exception {
        long id = book(CUSTOMER);

        api.perform(post("/api/reservations/{id}/cancel", id)).andExpect(status().isForbidden());
        api.perform(post("/api/reservations/{id}/cancel", id).with(csrf())).andExpect(status().isUnauthorized());
        api.perform(post("/api/reservations/{id}/cancel", id).with(user("admin@example.com").roles("ADMIN")).with(csrf()))
                .andExpect(status().isForbidden());
        api.perform(post("/api/reservations/{id}/cancel", id).with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(status().isForbidden());
        assertThat(reservationStatus(id)).isEqualTo("Confirmed");
    }

    @Test
    @DisplayName("CAN-08: The state machine only allows Confirmed -> Payment Failed or Cancelled")
    void stateMachine() {
        assertThat(Status.CONFIRMED.canMoveTo(Status.CANCELLED)).isTrue();
        assertThat(Status.CONFIRMED.canMoveTo(Status.PAYMENT_FAILED)).isTrue();
        assertThat(Status.CONFIRMED.canMoveTo(Status.CONFIRMED)).isFalse();
        for (Status end : new Status[] {Status.CANCELLED, Status.PAYMENT_FAILED}) {
            for (Status next : Status.values()) {
                assertThat(end.canMoveTo(next)).as(end + " -> " + next).isFalse();
            }
        }
        assertThat(Status.fromLabel("Payment Failed")).isEqualTo(Status.PAYMENT_FAILED);
    }

    @Test
    @DisplayName("CAN-09: A declined booking cannot be cancelled (Payment Failed is final)")
    void paymentFailedIsFinal() throws Exception {
        reserve(CUSTOMER, machine, tomorrow(), tomorrow().plus(1, ChronoUnit.HOURS), DECLINED_CARD)
                .andExpect(status().isPaymentRequired());
        long id = database.sql("SELECT id FROM reservations WHERE machine_id = :m").param("m", machine)
                .query(Long.class).single();

        cancel(CUSTOMER, id).andExpect(status().isConflict());
        assertThat(reservationStatus(id)).isEqualTo("Payment Failed");
    }

    private ResultActions adminCancel(long id) throws Exception {
        return api.perform(post("/api/admin/reservations/{id}/cancel", id)
                .with(user("cancel.admin@example.com").roles("ADMIN"))
                .with(csrf()));
    }

    @Test
    @DisplayName("CAN-10: An admin cancels a customer's upcoming booking; it is refunded and the customer is notified")
    void adminCancelRefundsAndNotifies() throws Exception {
        long id = book(CUSTOMER);

        adminCancel(id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("Cancelled"))
                .andExpect(jsonPath("$.refundedCents").value(1130));

        assertThat(reservationStatus(id)).isEqualTo("Cancelled");
        assertThat(paymentStatus(id)).isEqualTo("REFUNDED");
        verify(stripe).refund("pi_test_paid", 1130, "refund-pi_test_paid-" + id);
        api.perform(get("/api/notifications").with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(jsonPath("$[0].message", containsString("by the laundromat")))
                .andExpect(jsonPath("$[0].message", containsString("$11.30 CAD has been refunded")));
    }

    @Test
    @DisplayName("CAN-11: Admins follow the same rules: no second cancel, no unknown id, customers cannot use it")
    void adminCancelRules() throws Exception {
        long id = book(CUSTOMER);
        adminCancel(id).andExpect(status().isOk());
        adminCancel(id).andExpect(status().isConflict());
        adminCancel(999_999_999L).andExpect(status().isNotFound());

        long other = book(OTHER);
        api.perform(post("/api/admin/reservations/{id}/cancel", other)
                        .with(user(CUSTOMER).roles("CUSTOMER")).with(csrf()))
                .andExpect(status().isForbidden());
        assertThat(reservationStatus(other)).isEqualTo("Confirmed");
    }

    @Test
    @DisplayName("CAN-12: An admin cannot cancel a booking that has already started")
    void adminCannotCancelStarted() throws Exception {
        long id = book(CUSTOMER);
        database.sql("UPDATE reservations SET starts_at = now() - interval '10 minutes', ends_at = now() + interval '50 minutes' WHERE id = :id")
                .param("id", id).update();

        adminCancel(id).andExpect(status().isConflict());
        assertThat(reservationStatus(id)).isEqualTo("Confirmed");
        verify(stripe, never()).refund(any(), anyInt(), any());
    }
}
