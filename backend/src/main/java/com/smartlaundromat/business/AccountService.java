package com.smartlaundromat.business;

import java.util.Locale;
import java.util.Optional;

import com.smartlaundromat.business.ApplicationException.Reason;
import com.smartlaundromat.model.AccountCredentials;
import com.smartlaundromat.dataaccess.AccountRepository;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

// Business rules for customer accounts: registering and finding sign-in details.
@Service
public class AccountService {
    private final AccountRepository accounts;
    private final PasswordEncoder passwords;

    // Spring supplies what this class needs.
    public AccountService(AccountRepository accounts, PasswordEncoder passwords) {
        this.accounts = accounts;
        this.passwords = passwords;
    }

    // Creates a customer account. The password is hashed before it is saved.
    public void register(String name, String email, String password) {
        // The database ignores a duplicate email, so created is false when the email is taken.
        boolean created = accounts.createCustomer(name.strip(), normalizeEmail(email), passwords.encode(password));
        if (!created) {
            throw new ApplicationException(Reason.CONFLICT, "An account with that email already exists.");
        }
    }

    // Finds the email, password hash and role that Spring Security needs to sign someone in.
    public Optional<AccountCredentials> findCredentials(String email) {
        return accounts.findCredentials(normalizeEmail(email));
    }

    // Trims and lowercases emails so the same address always matches.
    private static String normalizeEmail(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }
}
