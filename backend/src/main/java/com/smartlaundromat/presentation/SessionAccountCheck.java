package com.smartlaundromat.presentation;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import com.smartlaundromat.business.AccountService;
import com.smartlaundromat.model.AccountCredentials;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

// A session remembers who signed in and their role at the moment of sign-in.
// If the account is later removed, disabled, or its role changes (for example an admin is
// demoted to customer), that old session must not keep the old access.
// So on every request this checks the account in the database. If it is gone or
// its role no longer matches the session, the session is deleted on the server
// and the request continues as signed out, which returns 401.
// It is created in SecurityConfig, not as a @Component, so it only runs inside Spring Security.
class SessionAccountCheck extends OncePerRequestFilter {
    // Marks a request whose session was just ended here, so the 401 can explain why.
    static final String REVOKED = SessionAccountCheck.class.getName() + ".REVOKED";

    private final AccountService accounts;

    SessionAccountCheck(AccountService accounts) {
        this.accounts = accounts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        // Only sign-ins that come from a session cookie are checked; that is the only way to be signed in.
        if (request.getRequestedSessionId() != null && isSignedIn(auth)
                && !stillMatches(auth, accounts.findCredentials(auth.getName()))) {
            // Delete the server-side session so the cookie stops working everywhere.
            HttpSession session = request.getSession(false);
            if (session != null) session.invalidate();
            SecurityContextHolder.clearContext();
            request.setAttribute(REVOKED, true);
        }
        chain.doFilter(request, response);
    }

    private static boolean isSignedIn(Authentication auth) {
        return auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
    }

    // True when the account still exists, is active, and has exactly the role the session was given.
    private static boolean stillMatches(Authentication auth, Optional<AccountCredentials> account) {
        return account
                .filter(AccountCredentials::active)
                .map(current -> auth.getAuthorities().stream()
                        .map(Object::toString)
                        .toList()
                        .equals(List.of("ROLE_" + current.role())))
                .orElse(false);
    }
}
