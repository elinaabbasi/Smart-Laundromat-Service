package com.smartlaundromat;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

// Tests for the Content-Security-Policy header and request ids.
@DisplayName("Security headers and request ids")
class SecurityHeadersTest extends ApiTest {

    @Test
    @DisplayName("HDR-01: The page and the API send a Content-Security-Policy that blocks inline and outside scripts")
    void contentSecurityPolicy() throws Exception {
        for (String path : new String[] {"/", "/api/csrf"}) {
            api.perform(get(path))
                    .andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")))
                    .andExpect(header().string("Content-Security-Policy", containsString("script-src 'self'")))
                    .andExpect(header().string("Content-Security-Policy", containsString("object-src 'none'")))
                    .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")));
        }
    }

    @Test
    @DisplayName("HDR-02: Every API response carries a new random X-Request-Id")
    void newRequestId() throws Exception {
        api.perform(get("/api/csrf"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", matchesPattern("[0-9a-f-]{36}")));
    }

    @Test
    @DisplayName("HDR-03: A safe X-Request-Id from the caller is kept; an unsafe one is replaced")
    void callerRequestId() throws Exception {
        api.perform(get("/api/csrf").header("X-Request-Id", "checkout-42"))
                .andExpect(header().string("X-Request-Id", "checkout-42"));
        api.perform(get("/api/csrf").header("X-Request-Id", "bad id\nINFO forged log line"))
                .andExpect(header().string("X-Request-Id", matchesPattern("[0-9a-f-]{36}")));
    }
}
