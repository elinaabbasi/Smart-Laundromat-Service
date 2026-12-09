package com.smartlaundromat.dataaccess;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.stereotype.Component;

// Shares live-update messages between every running copy (instance) of the app, using
// PostgreSQL's LISTEN/NOTIFY. Each instance listens on one channel. When data changes,
// the instance that made the change sends NOTIFY, and PostgreSQL passes it to every
// listening instance, including itself. Each instance then tells its own open pages.
// Without this, a page connected to one instance would not hear about a change made on another.
//
// The message is only a short word such as "machines". If PostgreSQL cannot be reached,
// the message is delivered to this instance's pages only, and the page's once-a-minute
// check covers the rest.
@Component
public class ChangeChannel {
    private static final Logger log = LoggerFactory.getLogger(ChangeChannel.class);
    static final String CHANNEL = "live_updates";
    // Only short lowercase words are passed on, so nothing else can be pushed to pages.
    private static final Pattern VALID_CHANGE = Pattern.compile("[a-z]{1,30}");

    private final DataSource dataSource;
    private final DataSourceProperties database;
    private final List<Consumer<String>> subscribers = new CopyOnWriteArrayList<>();
    private final CountDownLatch listening = new CountDownLatch(1);
    private volatile boolean running = true;
    private volatile Connection listenConnection;
    private Thread listener;

    public ChangeChannel(DataSource dataSource, DataSourceProperties database) {
        this.dataSource = dataSource;
        this.database = database;
    }

    // Called with each change word heard on the channel.
    public void subscribe(Consumer<String> subscriber) {
        subscribers.add(subscriber);
    }

    // Sends a change to every instance. pg_notify runs on its own connection in auto-commit
    // mode, so it is delivered at once (callers only announce after their own commit).
    public void announce(String change) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement notify = connection.prepareStatement("SELECT pg_notify(?, ?)")) {
            connection.setAutoCommit(true);
            notify.setString(1, CHANNEL);
            notify.setString(2, change);
            notify.execute();
        } catch (SQLException error) {
            log.warn("Could not share live update '{}' with other instances: {}", change, error.getMessage());
            deliver(change);
        }
    }

    @PostConstruct
    void start() throws InterruptedException {
        listener = new Thread(this::listen, "live-updates-listener");
        listener.setDaemon(true);
        listener.start();
        // Wait briefly so changes made right after start-up are not missed.
        listening.await(5, TimeUnit.SECONDS);
    }

    // Keeps one connection open with LISTEN, and reconnects if it drops.
    // It is a separate connection, not one from the pool, so it never takes a request's connection.
    private void listen() {
        while (running) {
            try (Connection connection = DriverManager.getConnection(database.determineUrl(),
                    database.determineUsername(), database.determinePassword());
                 Statement statement = connection.createStatement()) {
                listenConnection = connection;
                statement.execute("LISTEN " + CHANNEL);
                listening.countDown();
                PGConnection postgres = connection.unwrap(PGConnection.class);
                while (running) {
                    PGNotification[] notifications = postgres.getNotifications(5000);
                    if (notifications == null) continue;
                    for (PGNotification notification : notifications) {
                        deliver(notification.getParameter());
                    }
                }
            } catch (SQLException error) {
                if (!running) return;
                log.warn("Live updates listener lost its database connection, retrying: {}", error.getMessage());
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }
    }

    private void deliver(String change) {
        if (change == null || !VALID_CHANGE.matcher(change).matches()) return;
        for (Consumer<String> subscriber : subscribers) {
            try {
                subscriber.accept(change);
            } catch (RuntimeException error) {
                log.warn("Live update '{}' could not be delivered: {}", change, error.getMessage());
            }
        }
    }

    @PreDestroy
    void stop() {
        running = false;
        try {
            Connection connection = listenConnection;
            if (connection != null) connection.close();
        } catch (SQLException ignored) {
            // Shutting down anyway.
        }
        if (listener != null) listener.interrupt();
    }
}
