package com.smartlaundromat.presentation;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import com.smartlaundromat.business.MachinesChanged;
import com.smartlaundromat.business.ReservationCancelled;
import com.smartlaundromat.business.ReservationConfirmed;
import com.smartlaundromat.dataaccess.ChangeChannel;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

// Live updates with Server-Sent Events (SSE). Each open, signed-in page keeps one connection to
// GET /api/events. When the server's data changes, the server sends a short message such as
// "machines" down every connection, and the page then fetches the new data through the normal API.
// So the server starts the update, and nobody has to refresh the browser.
//
// The messages carry no data, only what kind of thing changed. Every page still loads the data
// itself through the API, where the usual sign-in and role checks apply, so a message can never
// show anyone something they are not allowed to see.
//
// Messages are sent only after the database transaction commits, so a page never fetches data
// that is then rolled back. Connections are kept in each app instance's memory, so a message is
// passed through PostgreSQL (ChangeChannel, LISTEN/NOTIFY) to every instance, and each one tells
// its own pages. The page also checks again every minute and whenever it comes back into view,
// in case a message is missed.
@RestController
public class LiveUpdates {
    private static final Logger log = LoggerFactory.getLogger(LiveUpdates.class);
    // A connection is closed after this long; the browser reconnects by itself.
    private static final long CONNECTION_MILLIS = TimeUnit.MINUTES.toMillis(30);
    // A comment line is sent this often so proxies do not close a quiet connection.
    private static final long HEARTBEAT_SECONDS = 25;
    // At most this many open connections, so they cannot use up the server.
    static final int MAX_CONNECTIONS = 1000;

    private final List<SseEmitter> connections = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "live-updates-heartbeat");
        thread.setDaemon(true);
        return thread;
    });

    private final ChangeChannel channel;

    public LiveUpdates(ChangeChannel channel) {
        this.channel = channel;
        // Every instance hears every change (its own too) and passes it to its own pages.
        channel.subscribe(this::broadcast);
        heartbeat.scheduleAtFixedRate(this::sendHeartbeat, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
    }

    // Opens a live connection for the signed-in user (any role; see SecurityConfig).
    @GetMapping(path = "/api/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events() {
        if (connections.size() >= MAX_CONNECTIONS) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Too many live connections.");
        }
        SseEmitter connection = new SseEmitter(CONNECTION_MILLIS);
        connections.add(connection);
        connection.onCompletion(() -> connections.remove(connection));
        connection.onTimeout(connection::complete);
        connection.onError(error -> connections.remove(connection));
        // Tell the page the connection works. "retry" is how long the browser waits before reconnecting.
        send(connection, SseEmitter.event().name("ready").data("").reconnectTime(5000));
        return connection;
    }

    // An admin changed a machine: pages reload the machine list.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMachinesChanged(MachinesChanged event) {
        channel.announce("machines");
    }

    // A booking was made: pages reload what depends on bookings (cart availability, admin tables).
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onReservationConfirmed(ReservationConfirmed event) {
        channel.announce("bookings");
    }

    // A booking was cancelled: the slot is free again.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onReservationCancelled(ReservationCancelled event) {
        channel.announce("bookings");
    }

    // How many pages are connected right now.
    int connectionCount() {
        return connections.size();
    }

    // Sends one message to every page open on this instance.
    void broadcast(String change) {
        for (SseEmitter connection : connections) {
            send(connection, SseEmitter.event().name(change).data(""));
        }
        log.debug("Live update '{}' sent to {} page(s)", change, connections.size());
    }

    private void sendHeartbeat() {
        for (SseEmitter connection : connections) {
            send(connection, SseEmitter.event().comment("keep-alive"));
        }
    }

    // A page that has gone away is dropped.
    private void send(SseEmitter connection, SseEmitter.SseEventBuilder message) {
        try {
            connection.send(message);
        } catch (IOException | IllegalStateException gone) {
            connections.remove(connection);
            connection.completeWithError(gone);
        }
    }

    @PreDestroy
    void stop() {
        heartbeat.shutdownNow();
        connections.forEach(SseEmitter::complete);
    }
}
