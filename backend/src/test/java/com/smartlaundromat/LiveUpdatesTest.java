package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import com.smartlaundromat.business.MachinesChanged;
import com.smartlaundromat.business.ReservationConfirmed;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

// Tests for live updates: the server tells open pages when data changes (Server-Sent Events).
// These tests run outside the shared test transaction, because messages are only sent after a
// real commit. Anything they save is deleted at the end.
@DisplayName("Live updates")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class LiveUpdatesTest extends ApiTest {

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private TransactionTemplate transactions;

    // Opens a live connection as a signed-in user and returns the response it streams into.
    private MockHttpServletResponse connect(String email, String role) throws Exception {
        return api.perform(get("/api/events").with(user(email).roles(role)))
                .andExpect(request().asyncStarted())
                .andReturn().getResponse();
    }

    @Test
    @DisplayName("LIVE-01: Only signed-in users can open a live connection")
    void needsSignIn() throws Exception {
        api.perform(get("/api/events")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("LIVE-02: A signed-in customer or admin gets an event stream that starts with \"ready\"")
    void connectionStarts() throws Exception {
        for (String role : new String[] {"CUSTOMER", "ADMIN"}) {
            MockHttpServletResponse stream = connect("live." + role.toLowerCase() + "@example.com", role);
            assertThat(stream.getContentType()).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
            assertThat(stream.getContentAsString()).contains("event:ready");
        }
    }

    @Test
    @DisplayName("LIVE-03: When an admin changes a machine, open customer pages are told at once, without a refresh")
    void adminChangeIsPushed() throws Exception {
        MockHttpServletResponse stream = connect("live.customer@example.com", "CUSTOMER");
        String name = "Live Washer " + UUID.randomUUID();
        try {
            api.perform(post("/api/admin/machines").with(user("live.admin@example.com").roles("ADMIN")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"name": "%s", "type": "WASHER", "status": "AVAILABLE"}
                                    """.formatted(name)))
                    .andExpect(status().isCreated());

            assertThat(waitFor(stream, "event:machines")).contains("event:machines");
        } finally {
            database.sql("DELETE FROM machines WHERE name = :name").param("name", name).update();
        }
    }

    @Test
    @DisplayName("LIVE-04: A new or cancelled booking is pushed as \"bookings\"")
    void bookingIsPushed() throws Exception {
        MockHttpServletResponse stream = connect("live.admin@example.com", "ADMIN");
        // The booking event also saves a notification, so it needs a real customer.
        long customerId = addCustomer("live.booker." + UUID.randomUUID() + "@example.com");
        try {
            events.publishEvent(new ReservationConfirmed(customerId, 1, "Any machine"));

            assertThat(waitFor(stream, "event:bookings")).contains("event:bookings");
        } finally {
            database.sql("DELETE FROM notifications WHERE customer_id = :id").param("id", customerId).update();
            database.sql("DELETE FROM customers WHERE id = :id").param("id", customerId).update();
        }
    }

    @Test
    @DisplayName("LIVE-05: A change that is rolled back is never announced")
    void rolledBackChangeIsNotPushed() throws Exception {
        MockHttpServletResponse stream = connect("live.customer@example.com", "CUSTOMER");

        transactions.executeWithoutResult(transaction -> {
            events.publishEvent(new MachinesChanged(1));
            transaction.setRollbackOnly();
        });

        // Give a wrongly sent message time to arrive before checking it did not.
        assertThat(waitFor(stream, "event:machines", 1500)).doesNotContain("event:machines");
    }

    @Test
    @DisplayName("LIVE-06: Messages only say what kind of thing changed, never any data")
    void messagesCarryNoData() throws Exception {
        MockHttpServletResponse stream = connect("live.customer@example.com", "CUSTOMER");
        events.publishEvent(new MachinesChanged(42));

        for (String line : waitFor(stream, "event:machines").split("\n")) {
            if (line.startsWith("data:")) {
                assertThat(line).isEqualTo("data:");
            }
        }
    }

    // Messages travel through PostgreSQL (LISTEN/NOTIFY), so they arrive a moment later.
    private static String waitFor(MockHttpServletResponse stream, String text) throws Exception {
        return waitFor(stream, text, 5000);
    }

    private static String waitFor(MockHttpServletResponse stream, String text, long millis) throws Exception {
        long deadline = System.currentTimeMillis() + millis;
        while (!stream.getContentAsString().contains(text) && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        return stream.getContentAsString();
    }

    @Test
    @DisplayName("LIVE-07: A change made on another app instance reaches pages on this one (PostgreSQL NOTIFY)")
    void otherInstanceChangeIsPushed() throws Exception {
        MockHttpServletResponse stream = connect("live.customer@example.com", "CUSTOMER");

        // This is what another instance sends after it changes a machine.
        database.sql("SELECT pg_notify('live_updates', 'machines')").query(String.class).single();

        assertThat(waitFor(stream, "event:machines")).contains("event:machines");
    }

    @Test
    @DisplayName("LIVE-08: Anything but a plain change word on the channel is ignored")
    void unknownMessagesIgnored() throws Exception {
        MockHttpServletResponse stream = connect("live.customer@example.com", "CUSTOMER");

        database.sql("SELECT pg_notify('live_updates', 'machines\ndata: <script>')").query(String.class).single();

        assertThat(waitFor(stream, "script", 1500)).doesNotContain("script").doesNotContain("event:machines");
    }
}
