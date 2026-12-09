package com.smartlaundromat.business;

import java.time.Duration;
import java.util.Locale;

import com.smartlaundromat.dataaccess.LoginFailureRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

// Slows down password guessing (brute force and credential stuffing).
// After too many failed sign-ins for one email, or from one IP address, within the window,
// further sign-in attempts are refused with 429 until the window passes.
// A successful sign-in clears that email's failures.
@Service
public class LoginThrottle {
    private static final Logger log = LoggerFactory.getLogger(LoginThrottle.class);

    private final LoginFailureRepository failures;
    private final int maxPerEmail;
    private final int maxPerIp;
    private final Duration window;

    public LoginThrottle(LoginFailureRepository failures,
            @Value("${laundromat.login.max-failures-per-email:5}") int maxPerEmail,
            @Value("${laundromat.login.max-failures-per-ip:20}") int maxPerIp,
            @Value("${laundromat.login.window:15m}") Duration window) {
        this.failures = failures;
        this.maxPerEmail = maxPerEmail;
        this.maxPerIp = maxPerIp;
        this.window = window;
    }

    // How long a blocked client should wait before trying again.
    public Duration window() {
        return window;
    }

    // True if this email or IP address has failed too often recently.
    public boolean isBlocked(String email, String ip) {
        boolean blocked = failures.countForEmail(normalize(email), window) >= maxPerEmail
                || failures.countForIp(ip, window) >= maxPerIp;
        if (blocked) {
            // The email is not logged, only that a block happened.
            log.warn("Sign-in blocked after too many failed attempts");
        }
        return blocked;
    }

    // Records a failed sign-in and drops attempts that are too old to count.
    public void recordFailure(String email, String ip) {
        failures.deleteOlderThan(window);
        failures.record(normalize(email), ip);
    }

    // A successful sign-in clears the email's failures.
    public void recordSuccess(String email) {
        failures.clearEmail(normalize(email));
    }

    // Emails are matched the same way as at sign-in: trimmed and lowercase.
    private static String normalize(String email) {
        String normalized = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
        // Longer than any valid email (the column holds 254 characters).
        return normalized.length() > 254 ? normalized.substring(0, 254) : normalized;
    }
}
