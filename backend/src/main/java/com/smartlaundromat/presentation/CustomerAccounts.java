package com.smartlaundromat.presentation;

import com.smartlaundromat.business.AccountService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// Account API: register, check the session and get a CSRF token.
// Sign-in and sign-out are handled by Spring Security (see SecurityConfig).
@RestController
@RequestMapping("/api")
public class CustomerAccounts {
    private final AccountService accounts;

    // Spring supplies what this class needs.
    public CustomerAccounts(AccountService accounts) {
        this.accounts = accounts;
    }

    // Gives the page a CSRF token to send with every request that changes data.
    @GetMapping("/csrf")
    public CsrfToken csrf(CsrfToken token) {
        return token;
    }

    // Tells the page whether the signed-in user is an admin or a customer.
    @GetMapping("/session")
    public AccountRole session(HttpServletRequest request) {
        return new AccountRole(request.isUserInRole("ADMIN") ? "ADMIN" : "CUSTOMER");
    }

    // Creates a customer account. Returns 201.
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public void register(@Valid @RequestBody Registration request) {
        accounts.register(request.name(), request.email(), request.password());
    }

    // The registration form. The annotations check it before the code runs.
    public record Registration(
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(min = 8, max = 128) String password) {}

    // The signed-in user's role.
    public record AccountRole(String role) {}
}
