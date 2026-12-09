
package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.smartlaundromat.business.ApplicationException;
import com.smartlaundromat.business.ApplicationException.Reason;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// Tests for section 5.3: bookings made at the same moment must never double-book a machine.
// These tests commit their data for real, so they clean up after themselves.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Section 5.3: Transactions and Concurrency")
class ConcurrencyTest extends ApiTest {

    // The ids of everything a test creates, so cleanup deletes exactly those rows.
    private final List<Long> customerIds = new ArrayList<>();
    private final List<Long> machineIds = new ArrayList<>();

    // Two customers who book at the same time. The suffix keeps this run's data unique.
    private String firstEmail;
    private String secondEmail;
    private String suffix;

    // The machine they compete for, and the one-hour slot they both want.
    private long machine;
    private Instant start;
    private Instant end;

    // Runs before each test: creates two customers and one machine, and picks a one-hour slot tomorrow.
    @BeforeEach
    void setup() {
        suffix = UUID.randomUUID().toString();

        firstEmail = createCustomer("first");
        secondEmail = createCustomer("second");

        machine = createMachine("Washer");

        start = tomorrow();
        end = start.plusSeconds(3600);
    }

    // Adds a customer and remembers its id for cleanup.
    private String createCustomer(String label) {
        String email = "concurrency." + label + "."
                + suffix + "@example.com";

        customerIds.add(addCustomer(email));
        return email;
    }

    // Adds a machine and remembers its id for cleanup.
    private long createMachine(String label) {
        long id = addMachine(
                "Concurrency " + label + " " + suffix,
                "WASHER",
                "AVAILABLE");

        machineIds.add(id);
        return id;
    }

    // Tries one booking and returns the HTTP status.
    private int bookingStatus(
            String email,
            long machineId,
            Instant startsAt,
            Instant endsAt) throws Exception {

        return reserve(email, machineId, startsAt, endsAt)
                .andReturn()
                .getResponse()
                .getStatus();
    }

    // Runs all the requests at the same moment on separate threads.
    // Returns each request's HTTP status.
    private List<Integer> runTogether(
            List<Callable<Integer>> requests) throws Exception {

        ExecutorService executor =
                Executors.newFixedThreadPool(requests.size());

        // ready counts the threads that are waiting. startSignal lets them all go at once.
        CountDownLatch ready =
                new CountDownLatch(requests.size());

        CountDownLatch startSignal = new CountDownLatch(1);

        List<Future<Integer>> futures = new ArrayList<>();

        try {
            for (Callable<Integer> request : requests) {
                futures.add(executor.submit(() -> {
                    ready.countDown();

                    if (!startSignal.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "Timed out waiting for start signal");
                    }

                    return request.call();
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();

            // Release all requests at approximately the same time.
            startSignal.countDown();

            List<Integer> results = new ArrayList<>();

            for (Future<Integer> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }

            return results;

        } finally {
            startSignal.countDown();
            executor.shutdownNow();

            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException(
                        "Concurrent requests did not terminate");
            }
        }
    }

    // How many Confirmed reservations this machine has.
    private long confirmedReservations(long machineId) {
        return database.sql("""
                SELECT COUNT(*)
                FROM reservations
                WHERE machine_id = :machineId
                  AND status = 'Confirmed'
                """)
                .param("machineId", machineId)
                .query(Long.class)
                .single();
    }

    // How many successful payments belong to this machine.
    private long successfulPayments(long machineId) {
        return database.sql("""
                SELECT COUNT(*)
                FROM reservation_payments p
                JOIN reservations r
                    ON r.id = p.reservation_id
                WHERE r.machine_id = :machineId
                  AND p.status = 'SUCCEEDED'
                """)
                .param("machineId", machineId)
                .query(Long.class)
                .single();
    }

    // All reservations for this machine, whatever their status.
    private long totalReservations(long machineId) {
        return database.sql("""
                SELECT COUNT(*)
                FROM reservations
                WHERE machine_id = :machineId
                """)
                .param("machineId", machineId)
                .query(Long.class)
                .single();
    }

    // All payment attempts for this machine.
    private long totalPayments(long machineId) {
        return database.sql("""
                SELECT COUNT(*)
                FROM reservation_payments p
                JOIN reservations r
                    ON r.id = p.reservation_id
                WHERE r.machine_id = :machineId
                """)
                .param("machineId", machineId)
                .query(Long.class)
                .single();
    }

    @Test
    @DisplayName("TX-01: Simultaneous identical bookings allow only one success")
    void simultaneousIdenticalBookings() throws Exception {
        List<Integer> results = runTogether(List.of(
                () -> bookingStatus(
                        firstEmail, machine, start, end),
                () -> bookingStatus(
                        secondEmail, machine, start, end)
        ));

        assertThat(results)
                .containsExactlyInAnyOrder(201, 409);

        assertThat(confirmedReservations(machine)).isEqualTo(1);
        assertThat(successfulPayments(machine)).isEqualTo(1);
        assertThat(totalReservations(machine)).isEqualTo(1);

        verify(stripe, times(1))
                .pay(any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("TX-02: Simultaneous partially overlapping bookings are rejected")
    void simultaneousPartialOverlap() throws Exception {
        List<Integer> results = runTogether(List.of(
                () -> bookingStatus(
                        firstEmail, machine, start, end),
                () -> bookingStatus(
                        secondEmail, machine,
                        start.plusSeconds(1800),
                        end.plusSeconds(1800))
        ));

        assertThat(results)
                .containsExactlyInAnyOrder(201, 409);

        assertThat(confirmedReservations(machine)).isEqualTo(1);
        assertThat(successfulPayments(machine)).isEqualTo(1);

        verify(stripe, times(1))
                .pay(any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("TX-03: Concurrent bookings on different machines both succeed")
    void concurrentDifferentMachines() throws Exception {
        long secondMachine = createMachine("Second Washer");

        List<Integer> results = runTogether(List.of(
                () -> bookingStatus(
                        firstEmail, machine, start, end),
                () -> bookingStatus(
                        secondEmail, secondMachine, start, end)
        ));

        assertThat(results)
                .containsExactlyInAnyOrder(201, 201);

        assertThat(confirmedReservations(machine)).isEqualTo(1);
        assertThat(confirmedReservations(secondMachine)).isEqualTo(1);

        assertThat(successfulPayments(machine)).isEqualTo(1);
        assertThat(successfulPayments(secondMachine)).isEqualTo(1);

        verify(stripe, times(2))
                .pay(any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("TX-04: Concurrent adjacent reservations both succeed")
    void concurrentAdjacentBookings() throws Exception {
        List<Integer> results = runTogether(List.of(
                () -> bookingStatus(
                        firstEmail, machine, start, end),
                () -> bookingStatus(
                        secondEmail, machine,
                        end, end.plusSeconds(3600))
        ));

        assertThat(results)
                .containsExactlyInAnyOrder(201, 201);

        assertThat(confirmedReservations(machine)).isEqualTo(2);
        assertThat(successfulPayments(machine)).isEqualTo(2);
    }

    @Test
    @DisplayName("TX-05: Duplicate simultaneous requests from one customer")
    void sameCustomerDuplicateRequests() throws Exception {
        List<Integer> results = runTogether(List.of(
                () -> bookingStatus(
                        firstEmail, machine, start, end),
                () -> bookingStatus(
                        firstEmail, machine, start, end)
        ));

        assertThat(results)
                .containsExactlyInAnyOrder(201, 409);

        assertThat(confirmedReservations(machine)).isEqualTo(1);
        assertThat(successfulPayments(machine)).isEqualTo(1);

        verify(stripe, times(1))
                .pay(any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("TX-06: Five customers compete for one reservation slot")
    void multipleCustomersCompete() throws Exception {
        String third = createCustomer("third");
        String fourth = createCustomer("fourth");
        String fifth = createCustomer("fifth");

        List<Integer> results = runTogether(List.of(
                () -> bookingStatus(firstEmail, machine, start, end),
                () -> bookingStatus(secondEmail, machine, start, end),
                () -> bookingStatus(third, machine, start, end),
                () -> bookingStatus(fourth, machine, start, end),
                () -> bookingStatus(fifth, machine, start, end)
        ));

        assertThat(results)
                .containsExactlyInAnyOrder(
                        201, 409, 409, 409, 409);

        assertThat(confirmedReservations(machine)).isEqualTo(1);
        assertThat(successfulPayments(machine)).isEqualTo(1);
        assertThat(totalReservations(machine)).isEqualTo(1);

        verify(stripe, times(1))
                .pay(any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("TX-07: Failed payment releases the reservation slot")
    void failedPaymentReleasesSlot() throws Exception {
        int declined = reserve(
                firstEmail, machine, start, end, DECLINED_CARD)
                .andReturn()
                .getResponse()
                .getStatus();

        assertThat(declined).isEqualTo(402);
        assertThat(confirmedReservations(machine)).isZero();

        int accepted = bookingStatus(
                secondEmail, machine, start, end);

        assertThat(accepted).isEqualTo(201);
        assertThat(confirmedReservations(machine)).isEqualTo(1);
        assertThat(successfulPayments(machine)).isEqualTo(1);
        assertThat(totalReservations(machine)).isEqualTo(2);
        assertThat(totalPayments(machine)).isEqualTo(2);
    }

    @Test
    @DisplayName("TX-08: Payment provider exception rolls back local transaction")
    void paymentExceptionRollsBack() throws Exception {
        when(stripe.pay(any(), anyInt(), any(), any(), any()))
                .thenThrow(new ApplicationException(
                        Reason.PAYMENT_PROVIDER_ERROR,
                        "Simulated provider failure"));

        int response = bookingStatus(
                firstEmail, machine, start, end);

        assertThat(response).isEqualTo(502);
        assertThat(totalReservations(machine)).isZero();
        assertThat(totalPayments(machine)).isZero();

        long notifications = database.sql("""
                SELECT COUNT(*)
                FROM notifications n
                JOIN customers c ON c.id = n.customer_id
                WHERE c.email = :email
                """)
                .param("email", firstEmail)
                .query(Long.class)
                .single();

        assertThat(notifications).isZero();
    }

    // These tests commit for real, so nothing is rolled back automatically. Delete the test data here.
    @AfterEach
    void cleanup() {
        // Delete only the records created by this test.
        // Remove dependent records before their parent records.

        for (long customerId : customerIds) {
            database.sql("""
                    DELETE FROM notifications
                    WHERE customer_id = :id
                    """)
                    .param("id", customerId)
                    .update();

            database.sql("""
                    DELETE FROM reservation_payments
                    WHERE reservation_id IN (
                        SELECT id
                        FROM reservations
                        WHERE customer_id = :id
                    )
                    """)
                    .param("id", customerId)
                    .update();

            database.sql("""
                    DELETE FROM reservations
                    WHERE customer_id = :id
                    """)
                    .param("id", customerId)
                    .update();

            database.sql("""
                    DELETE FROM orders
                    WHERE customer_id = :id
                    """)
                    .param("id", customerId)
                    .update();

            // The customer's cart is deleted with the customer (ON DELETE CASCADE).
            database.sql("""
                    DELETE FROM customers
                    WHERE id = :id
                    """)
                    .param("id", customerId)
                    .update();
        }

        for (long machineId : machineIds) {
            database.sql("""
                    DELETE FROM machines
                    WHERE id = :id
                    """)
                    .param("id", machineId)
                    .update();
        }
    }
}
