package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import javax.sql.DataSource;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smartlaundromat.business.ApplicationException;
import com.smartlaundromat.business.ApplicationException.Reason;
import com.zaxxer.hikari.HikariDataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

// Tests for section 7: the health check, request logging and database connection limits.
@DisplayName("Section 7: Performance, Reliability and Observability")
class ObservabilityTest extends ApiTest {
    // A customer and an admin used by the tests.
    private static final String CUSTOMER = "observability.customer@example.com";
    private static final String ADMIN = "observability.admin@example.com";

    // Lets a test read the connection pool settings.
    @Autowired
    DataSource dataSource;

    // Collects the log lines the app writes, so tests can check them.
    private Logger applicationLogger;
    private ListAppender<ILoggingEvent> captured;

    // A machine and a time slot used for bookings.
    private long washer;
    private Instant start;
    private Instant end;

    @BeforeEach
    void setUp() {
        addCustomer(CUSTOMER);
        addAccount("Observability Admin", ADMIN, "ADMIN");
        washer = addMachine("Observability Washer", "WASHER", "AVAILABLE");
        start = tomorrow();
        end = start.plus(30, ChronoUnit.MINUTES);

        // Collect the log lines the application writes during this test.
        captured = new ListAppender<>();
        captured.start();
        applicationLogger = (Logger) LoggerFactory.getLogger("com.smartlaundromat");
        applicationLogger.addAppender(captured);
    }

    // Stop collecting log lines so other tests are not affected.
    @AfterEach
    void stopCollectingLogLines() {
        applicationLogger.detachAppender(captured);
        captured.stop();
    }

    @Test
    @DisplayName("OBS-01: The health endpoint reports the service as UP without signing in")
    void healthEndpointIsPublic() throws Exception {
        api.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("OBS-02: The health endpoint hides component details from anonymous callers")
    void healthDetailsAreHiddenByDefault() throws Exception {
        api.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    @DisplayName("OBS-03: An admin sees the database component in the health report")
    void adminSeesDatabaseHealth() throws Exception {
        api.perform(get("/actuator/health").with(user(ADMIN).roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components.db.status").value("UP"));
    }

    @Test
    @DisplayName("OBS-04: Each API call is logged with its method, path, status and duration")
    void apiCallsAreLogged() throws Exception {
        api.perform(get("/api/reservations").with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(status().isOk());

        assertThat(messages())
                .anyMatch(line -> line.matches("GET /api/reservations -> 200 in \\d+ ms"));
    }

    @Test
    @DisplayName("OBS-05: A request rejected by security is logged with its 401 status")
    void rejectedRequestsAreLogged() throws Exception {
        api.perform(get("/api/reservations")).andExpect(status().isUnauthorized());

        assertThat(messages())
                .anyMatch(line -> line.matches("GET /api/reservations -> 401 in \\d+ ms"));
    }

    @Test
    @DisplayName("OBS-06: A confirmed reservation is logged with its id, machine, blocks and amount")
    void confirmedReservationIsLogged() throws Exception {
        reserve(CUSTOMER, washer, start, end).andExpect(status().isCreated());

        assertThat(messages()).anyMatch(line -> line.matches(
                "Reservation \\d+ confirmed: customer \\d+, machine " + washer + ", 1 block\\(s\\), 500 cents"));
    }

    @Test
    @DisplayName("OBS-07: A declined payment is logged as a warning")
    void declinedPaymentIsLoggedAsAWarning() throws Exception {
        reserve(CUSTOMER, washer, start, end, DECLINED_CARD).andExpect(status().isPaymentRequired());

        assertThat(captured.list).anyMatch(event -> event.getLevel() == Level.WARN
                && event.getFormattedMessage().contains("payment declined for machine " + washer));
    }

    @Test
    @DisplayName("OBS-08: Logs identify a customer by database id and never by email address")
    void logsHoldNoEmailAddresses() throws Exception {
        reserve(CUSTOMER, washer, start, end).andExpect(status().isCreated());

        assertThat(messages()).isNotEmpty();
        assertThat(messages()).noneMatch(line -> line.contains(CUSTOMER));
    }

    @Test
    @DisplayName("OBS-09: A failing payment provider returns 502 and is logged as an error")
    void providerFailureIsLoggedAsAnError() throws Exception {
        when(stripe.pay(any(), anyInt(), any(), any(), any())).thenThrow(new ApplicationException(
                Reason.PAYMENT_PROVIDER_ERROR, "Could not complete the Stripe test payment."));

        reserve(CUSTOMER, washer, start, end)
                .andExpect(status().isBadGateway())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Could not complete the Stripe test payment."));

        assertThat(captured.list).anyMatch(event -> event.getLevel() == Level.ERROR
                && event.getFormattedMessage().contains("Request failed with 502"));
    }

    @Test
    @DisplayName("OBS-10: An unknown API path returns 404 instead of a server error")
    void unknownPathReturnsNotFound() throws Exception {
        api.perform(get("/api/not-a-real-endpoint").with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("OBS-11: The connection pool is bounded and gives up rather than queueing forever")
    void connectionPoolIsBounded() throws Exception {
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);

        assertThat(pool.getMaximumPoolSize()).isEqualTo(20);
        assertThat(pool.getConnectionTimeout()).isEqualTo(10_000);
    }

    // The text of every log line collected so far.
    private List<String> messages() {
        return captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
