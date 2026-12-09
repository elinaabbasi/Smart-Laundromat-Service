package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.web.servlet.ResultActions;

// Tests for account status: admins can disable and re-enable customer accounts.
@DisplayName("Account status")
class AccountStatusTest extends ApiTest {
    private static final String CUSTOMER = "status.customer@example.com";
    private static final String ADMIN = "status.admin@example.com";

    // Sign-ins create sessions, which are not rolled back.
    @Autowired
    private JdbcIndexedSessionRepository sessions;

    private long customerId;
    private long adminId;

    @BeforeEach
    void setup() {
        customerId = addCustomer(CUSTOMER);
        adminId = addAccount("Status Admin", ADMIN, "ADMIN");
    }

    @AfterEach
    void deleteTestSessions() {
        sessions.findByPrincipalName(CUSTOMER).keySet().forEach(sessions::deleteById);
    }

    private ResultActions signIn() throws Exception {
        return api.perform(post("/api/login").with(csrf()).param("email", CUSTOMER).param("password", PASSWORD));
    }

    private ResultActions setActive(long id, String verb) throws Exception {
        return api.perform(post("/api/admin/customers/{id}/" + verb, id)
                .with(user(ADMIN).roles("ADMIN"))
                .with(csrf()));
    }

    @Test
    @DisplayName("ACC-01: The admin dashboard lists accounts with their role and status")
    void dashboardListsAccounts() throws Exception {
        api.perform(get("/api/admin").with(user(ADMIN).roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customers[?(@.email == '%s')].active".formatted(CUSTOMER)).value(true))
                .andExpect(jsonPath("$.customers[?(@.email == '%s')].role".formatted(ADMIN)).value("ADMIN"));
    }

    @Test
    @DisplayName("ACC-02: A disabled customer cannot sign in, and gets the same message as a wrong password")
    void disabledCannotSignIn() throws Exception {
        setActive(customerId, "disable")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));

        signIn()
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("The email or password is incorrect."));
    }

    @Test
    @DisplayName("ACC-03: Re-enabling the account lets the customer sign in again")
    void enableRestoresSignIn() throws Exception {
        setActive(customerId, "disable").andExpect(status().isOk());
        setActive(customerId, "enable")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true));

        signIn().andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("ACC-04: Disabling a signed-in customer ends their session on the next request")
    void disablingEndsSession() throws Exception {
        Cookie session = signIn().andExpect(status().isNoContent()).andReturn().getResponse().getCookie("SESSION");
        api.perform(get("/api/reservations").cookie(session)).andExpect(status().isOk());

        setActive(customerId, "disable").andExpect(status().isOk());

        api.perform(get("/api/reservations").cookie(session))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
        assertThat(sessions.findByPrincipalName(CUSTOMER)).isEmpty();
    }

    @Test
    @DisplayName("ACC-05: Admin accounts and unknown ids cannot be disabled (404)")
    void adminsCannotBeDisabled() throws Exception {
        setActive(adminId, "disable").andExpect(status().isNotFound());
        setActive(999_999_999L, "disable").andExpect(status().isNotFound());

        boolean active = database.sql("SELECT active FROM customers WHERE id = :id").param("id", adminId)
                .query(Boolean.class).single();
        assertThat(active).isTrue();
    }

    @Test
    @DisplayName("ACC-06: Only admins can change account status, and only with a CSRF token")
    void onlyAdmins() throws Exception {
        api.perform(post("/api/admin/customers/{id}/disable", customerId)
                        .with(user(CUSTOMER).roles("CUSTOMER")).with(csrf()))
                .andExpect(status().isForbidden());
        api.perform(post("/api/admin/customers/{id}/disable", customerId)
                        .with(user(ADMIN).roles("ADMIN")))
                .andExpect(status().isForbidden());

        boolean active = database.sql("SELECT active FROM customers WHERE id = :id").param("id", customerId)
                .query(Boolean.class).single();
        assertThat(active).isTrue();
    }
}
