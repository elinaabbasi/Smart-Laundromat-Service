
package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

// Tests for section 5.2: the database itself rejects bad data, even if the app code is bypassed.
@DisplayName("Section 5.2: Database Integrity")
class DatabaseIntegrityTest extends ApiTest {

    // Ids and times shared by the tests.
    private long customer;
    private long machine;
    private OffsetDateTime start;
    private OffsetDateTime end;

    // Runs before each test: adds one customer and one machine, and picks a one-hour slot tomorrow.
    @BeforeEach
    void setup() {
        customer = addCustomer("integrity.customer@example.com");
        machine = addMachine(
                "Integrity Washer", "WASHER", "AVAILABLE");

        start = tomorrow().atOffset(ZoneOffset.UTC);
        end = start.plusHours(1);
    }

    // Inserts a reservation row with plain SQL, skipping the app code, so the database rules can be tested.
    private long insertReservation(
            long customerId,
            Long machineId,
            OffsetDateTime startsAt,
            OffsetDateTime endsAt,
            String reservationStatus) {

        return database.sql("""
                INSERT INTO reservations
                    (customer_id, machine_id, machine,
                     starts_at, ends_at, status)
                VALUES
                    (:customerId, :machineId, :machineName,
                     :startsAt, :endsAt, :status)
                RETURNING id
                """)
                .param("customerId", customerId)
                .param("machineId", machineId, java.sql.Types.BIGINT)
                .param("machineName", "Integrity Washer")
                .param("startsAt", startsAt)
                .param("endsAt", endsAt)
                .param("status", reservationStatus)
                .query(Long.class)
                .single();
    }

    private void insertPayment(
            long reservationId,
            int amount,
            String paymentStatus) {

        database.sql("""
                INSERT INTO reservation_payments
                    (reservation_id, amount_cents, currency, status)
                VALUES
                    (:reservationId, :amount, 'CAD', :status)
                """)
                .param("reservationId", reservationId)
                .param("amount", amount)
                .param("status", paymentStatus)
                .update();
    }

    @Test
    @DisplayName("DB-01: Duplicate customer email is rejected")
    void duplicateCustomerEmail() {
        assertThatThrownBy(() ->
                addCustomer("integrity.customer@example.com"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-02: Invalid customer role is rejected")
    void invalidCustomerRole() {
        assertThatThrownBy(() ->
                addAccount("Invalid Role",
                        "invalid.role@example.com", "MANAGER"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-03: Duplicate machine name is rejected")
    void duplicateMachineName() {
        assertThatThrownBy(() ->
                addMachine("Integrity Washer",
                        "WASHER", "AVAILABLE"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-04: Invalid machine type is rejected")
    void invalidMachineType() {
        assertThatThrownBy(() ->
                addMachine("Invalid Machine",
                        "DISHWASHER", "AVAILABLE"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-05: Invalid machine status is rejected")
    void invalidMachineStatus() {
        assertThatThrownBy(() ->
                addMachine("Invalid Status Washer",
                        "WASHER", "BROKEN"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-06: Reservation requires an existing customer")
    void nonexistentCustomer() {
        assertThatThrownBy(() ->
                insertReservation(-1L, machine,
                        start, end, "Confirmed"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-07: Reservation requires an existing machine")
    void nonexistentMachine() {
        assertThatThrownBy(() ->
                insertReservation(customer, -1L,
                        start, end, "Confirmed"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-08: Reservation cannot have a NULL machine ID")
    void nullMachineId() {
        assertThatThrownBy(() ->
                insertReservation(customer, null,
                        start, end, "Confirmed"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-09: Invalid reservation status is rejected")
    void invalidReservationStatus() {
        assertThatThrownBy(() ->
                insertReservation(customer, machine,
                        start, end, "INVALID"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-10: Reservation end must be after its start")
    void invalidReservationTimes() {
        assertThatThrownBy(() ->
                insertReservation(customer, machine,
                        end, start, "Confirmed"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-11: Database rejects overlapping confirmed reservations")
    void overlappingReservations() {
        long secondCustomer =
                addCustomer("integrity.second@example.com");

        insertReservation(customer, machine,
                start, end, "Confirmed");

        assertThatThrownBy(() ->
                insertReservation(secondCustomer, machine,
                        start.plusMinutes(30),
                        end.plusMinutes(30), "Confirmed"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-12: Adjacent reservations are accepted")
    void adjacentReservations() {
        long first = insertReservation(customer, machine,
                start, end, "Confirmed");

        long second = insertReservation(customer, machine,
                end, end.plusHours(1), "Confirmed");

        assertThat(first).isPositive();
        assertThat(second).isPositive();
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    @DisplayName("DB-13: Payment requires an existing reservation")
    void nonexistentPaymentReservation() {
        assertThatThrownBy(() ->
                insertPayment(-1L, 500, "SUCCEEDED"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-14: Negative payment amount is rejected")
    void negativePaymentAmount() {
        long reservation = insertReservation(customer, machine,
                start, end, "Confirmed");

        assertThatThrownBy(() ->
                insertPayment(reservation, -500, "SUCCEEDED"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-15: Invalid payment status is rejected")
    void invalidPaymentStatus() {
        long reservation = insertReservation(customer, machine,
                start, end, "Confirmed");

        assertThatThrownBy(() ->
                insertPayment(reservation, 500, "INVALID"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-16: Duplicate successful payment is rejected")
    void duplicateSuccessfulPayment() {
        long reservation = insertReservation(customer, machine,
                start, end, "Confirmed");

        insertPayment(reservation, 500, "SUCCEEDED");

        assertThatThrownBy(() ->
                insertPayment(reservation, 500, "SUCCEEDED"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-17: Notification requires an existing customer")
    void nonexistentNotificationCustomer() {
        assertThatThrownBy(() ->
                database.sql("""
                        INSERT INTO notifications
                            (customer_id, message)
                        VALUES (-1, 'Test notification')
                        """).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-18: Zero payment amount is rejected")
    void zeroPaymentAmount() {
        long reservation = insertReservation(customer, machine,
                start, end, "Confirmed");

        assertThatThrownBy(() ->
                insertPayment(reservation, 0, "SUCCEEDED"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("DB-19: Failed payment does not block another reservation")
    void failedReservationDoesNotBlockSlot() {
        insertReservation(customer, machine,
                start, end, "Payment Failed");

        long reservation = insertReservation(customer, machine,
                start, end, "Confirmed");

        assertThat(reservation).isPositive();
    }

    @Test
    @DisplayName("DB-20: Cancelled reservation does not block another reservation")
    void cancelledReservationDoesNotBlockSlot() {
        insertReservation(customer, machine,
                start, end, "Cancelled");

        long reservation = insertReservation(customer, machine,
                start, end, "Confirmed");

        assertThat(reservation).isPositive();
    }

    @Test
    @DisplayName("DB-21: Equal reservation start and end times are rejected")
    void equalReservationTimes() {
        assertThatThrownBy(() ->
                insertReservation(customer, machine,
                        start, start, "Confirmed"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
