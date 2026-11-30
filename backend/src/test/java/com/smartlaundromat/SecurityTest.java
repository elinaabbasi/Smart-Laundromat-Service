
package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

import static org.springframework.security.test.web.servlet.request
        .SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request
        .SecurityMockMvcRequestPostProcessors.user;

import static org.springframework.test.web.servlet.request
        .MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request
        .MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request
        .MockMvcRequestBuilders.put;

import static org.springframework.test.web.servlet.result
        .MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result
        .MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result
        .MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

// Tests for sections 5.4 and 5.5: roles, injection attempts and sensitive data.
@DisplayName("Sections 5.4 and 5.5: Application Security")
class SecurityTest extends ApiTest {

    // A normal customer and an admin, used across the tests.
    private static final String CUSTOMER =
            "security.customer@example.com";

    private static final String ADMIN =
            "security.admin@example.com";

    private long machine;

    // Runs before each test: adds a customer, an admin and a washer.
    @BeforeEach
    void setup() {
        addCustomer(CUSTOMER);
        addAccount("Security Admin", ADMIN, "ADMIN");

        machine = addMachine(
                "Security Washer", "WASHER", "AVAILABLE");
    }

    @Test
    @DisplayName("SEC-01: Registration cannot assign the ADMIN role")
    void registrationCannotEscalatePrivileges() throws Exception {
        String email = "security.escalation@example.com";

        api.perform(post("/api/register")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "name": "Security Test",
                                    "email": "%s",
                                    "password": "%s",
                                    "role": "ADMIN"
                                }
                                """.formatted(email, PASSWORD)))
                .andExpect(status().isCreated());

        String role = database.sql("""
                SELECT role FROM customers
                WHERE email = :email
                """)
                .param("email", email)
                .query(String.class)
                .single();

        assertThat(role).isEqualTo("CUSTOMER");
    }

    @Test
    @DisplayName("SEC-02: SQL injection cannot bypass authentication")
    void loginSqlInjection() throws Exception {
        api.perform(post("/api/login")
                        .with(csrf())
                        .param("email", "' OR '1'='1' --")
                        .param("password", PASSWORD))
                .andExpect(status().isUnauthorized());

        api.perform(post("/api/login")
                        .with(csrf())
                        .param("email", CUSTOMER)
                        .param("password", "' OR '1'='1' --"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("SEC-03: SQL injection in machine filters is rejected")
    void machineFilterSqlInjection() throws Exception {
        api.perform(get("/api/machines")
                        .with(user(CUSTOMER).roles("CUSTOMER"))
                        .param("type", "WASHER' OR '1'='1"))
                .andExpect(status().isBadRequest());

        api.perform(get("/api/machines/" + machine)
                        .with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name")
                        .value("Security Washer"));
    }

    @Test
    @DisplayName("SEC-04: SQL-like registration input is stored as data")
    void registrationSqlInjection() throws Exception {
        String email = "security.injection@example.com";
        String name = "Robert'); DROP TABLE customers; --";

        api.perform(post("/api/register")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "name": "%s",
                                    "email": "%s",
                                    "password": "%s"
                                }
                                """.formatted(name, email, PASSWORD)))
                .andExpect(status().isCreated());

        String storedName = database.sql("""
                SELECT name FROM customers
                WHERE email = :email
                """)
                .param("email", email)
                .query(String.class)
                .single();

        assertThat(storedName).isEqualTo(name);

        long existingCustomer = database.sql("""
                SELECT COUNT(*) FROM customers
                WHERE email = :email
                """)
                .param("email", CUSTOMER)
                .query(Long.class)
                .single();

        assertThat(existingCustomer).isEqualTo(1);
    }

    @Test
    @DisplayName("SEC-05: Excessively long customer name is rejected")
    void excessiveNameLength() throws Exception {
        api.perform(post("/api/register")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "name": "%s",
                                    "email": "long.name@example.com",
                                    "password": "%s"
                                }
                                """.formatted("a".repeat(101), PASSWORD)))
                .andExpect(status().isBadRequest());

        long count = database.sql("""
                SELECT COUNT(*) FROM customers
                WHERE email = 'long.name@example.com'
                """)
                .query(Long.class)
                .single();

        assertThat(count).isZero();
    }

    @Test
    @DisplayName("SEC-06: Customer cannot deactivate a machine")
    void customerCannotDeactivateMachine() throws Exception {
        api.perform(post("/api/admin/machines/" + machine
                        + "/deactivate")
                        .with(user(CUSTOMER).roles("CUSTOMER"))
                        .with(csrf()))
                .andExpect(status().isForbidden());

        boolean active = database.sql("""
                SELECT active FROM machines
                WHERE id = :id
                """)
                .param("id", machine)
                .query(Boolean.class)
                .single();

        assertThat(active).isTrue();
    }

    @Test
    @DisplayName("SEC-07: Administrator cannot access customer reservations")
    void adminCannotAccessCustomerReservations() throws Exception {
        api.perform(get("/api/reservations")
                        .with(user(ADMIN).roles("ADMIN")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("SEC-08: Administrator cannot access customer notifications")
    void adminCannotAccessCustomerNotifications() throws Exception {
        api.perform(get("/api/notifications")
                        .with(user(ADMIN).roles("ADMIN")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("SEC-09: Administrator cannot create customer reservations")
    void adminCannotCreateCustomerReservation() throws Exception {
        api.perform(post("/api/reservations")
                        .with(user(ADMIN).roles("ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "machineId": %d,
                                    "startsAt": "%s",
                                    "endsAt": "%s",
                                    "testPaymentMethod": "pm_card_visa"
                                }
                                """.formatted(
                                machine,
                                tomorrow(),
                                tomorrow().plusSeconds(1800))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("SEC-10: Session response does not expose password information")
    void sessionDoesNotExposePassword() throws Exception {
        String hash = database.sql("""
                SELECT password_hash
                FROM customers
                WHERE email = :email
                """)
                .param("email", CUSTOMER)
                .query(String.class)
                .single();

        api.perform(get("/api/session")
                        .with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.password_hash").doesNotExist())
                .andExpect(content().string(
                        not(containsString(hash))))
                .andExpect(content().string(
                        not(containsString(PASSWORD))));
    }

    @Test
    @DisplayName("SEC-11: Admin dashboard does not expose password hashes")
    void adminDashboardDoesNotExposePasswords() throws Exception {
        String hash = database.sql("""
                SELECT password_hash
                FROM customers
                WHERE email = :email
                """)
                .param("email", CUSTOMER)
                .query(String.class)
                .single();

        api.perform(get("/api/admin")
                        .with(user(ADMIN).roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        not(containsString(hash))))
                .andExpect(content().string(
                        not(containsString("password_hash"))))
                .andExpect(content().string(
                        not(containsString("passwordHash"))));
    }

    @Test
    @DisplayName("SEC-12: Validation errors do not expose rejected passwords")
    void validationDoesNotExposePassword() throws Exception {
        String invalidPassword = "Secret7";

        api.perform(post("/api/register")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "name": "Security Test",
                                    "email": "security.error@example.com",
                                    "password": "%s"
                                }
                                """.formatted(invalidPassword)))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        not(containsString(invalidPassword))))
                .andExpect(jsonPath("$.trace").doesNotExist())
                .andExpect(jsonPath("$.exception").doesNotExist());
    }

    @Test
    @DisplayName("SEC-13: Malformed requests do not expose internal stack traces")
    void malformedRequestDoesNotExposeInternals() throws Exception {
        api.perform(post("/api/register")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.trace").doesNotExist())
                .andExpect(jsonPath("$.exception").doesNotExist())
                .andExpect(content().string(
                        not(containsString("java.lang."))))
                .andExpect(content().string(
                        not(containsString("org.postgresql"))));
    }

    @Test
    @DisplayName("SEC-14: Protected endpoints reject unauthenticated requests")
    void protectedEndpointsRequireAuthentication() throws Exception {
        String[] endpoints = {
                "/api/session",
                "/api/machines",
                "/api/reservations",
                "/api/notifications",
                "/api/admin",
                "/api/admin/summary"
        };

        for (String endpoint : endpoints) {
            api.perform(get(endpoint))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    @DisplayName("SEC-15: Admin machine updates require a CSRF token")
    void adminUpdateRequiresCsrf() throws Exception {
        api.perform(put("/api/admin/machines/" + machine)
                        .with(user(ADMIN).roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "name": "Security Washer",
                                    "type": "WASHER",
                                    "status": "IN_USE"
                                }
                                """))
                .andExpect(status().isForbidden());

        String machineStatus = database.sql("""
                SELECT status FROM machines
                WHERE id = :id
                """)
                .param("id", machine)
                .query(String.class)
                .single();

        assertThat(machineStatus).isEqualTo("AVAILABLE");
    }
}
