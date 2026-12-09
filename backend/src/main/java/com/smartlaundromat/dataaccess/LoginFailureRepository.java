package com.smartlaundromat.dataaccess;

import java.time.Duration;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

// Database access for failed sign-in attempts.
@Repository
public class LoginFailureRepository {
    private final JdbcClient database;

    public LoginFailureRepository(JdbcClient database) {
        this.database = database;
    }

    // Saves one failed attempt.
    public void record(String email, String ip) {
        database.sql("INSERT INTO login_failures (email, ip) VALUES (:email, :ip)")
                .param("email", email)
                .param("ip", ip)
                .update();
    }

    // Failed attempts for this email within the window.
    public int countForEmail(String email, Duration window) {
        return database.sql("""
                SELECT count(*) FROM login_failures
                WHERE email = :email AND failed_at > CURRENT_TIMESTAMP - make_interval(secs => :seconds)
                """)
                .param("email", email)
                .param("seconds", window.toSeconds())
                .query(Integer.class)
                .single();
    }

    // Failed attempts from this IP address within the window.
    public int countForIp(String ip, Duration window) {
        return database.sql("""
                SELECT count(*) FROM login_failures
                WHERE ip = :ip AND failed_at > CURRENT_TIMESTAMP - make_interval(secs => :seconds)
                """)
                .param("ip", ip)
                .param("seconds", window.toSeconds())
                .query(Integer.class)
                .single();
    }

    // Forgets the failures for an email after a successful sign-in.
    public void clearEmail(String email) {
        database.sql("DELETE FROM login_failures WHERE email = :email")
                .param("email", email)
                .update();
    }

    // Deletes attempts older than the window. They no longer count.
    public void deleteOlderThan(Duration window) {
        database.sql("DELETE FROM login_failures WHERE failed_at <= CURRENT_TIMESTAMP - make_interval(secs => :seconds)")
                .param("seconds", window.toSeconds())
                .update();
    }
}
