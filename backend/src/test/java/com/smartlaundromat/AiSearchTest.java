package com.smartlaundromat;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import com.smartlaundromat.business.AiClient;
import com.smartlaundromat.business.AiClient.SearchFilters;
import com.smartlaundromat.business.ApplicationException;
import com.smartlaundromat.business.ApplicationException.Reason;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

// Tests for UC10: AI machine search, using a fake AI so no real API key is needed.
@DisplayName("UC10: AI machine search")
class AiSearchTest extends ApiTest {
    // The signed-in customer used by the tests.
    static final String CUSTOMER = "ai.searcher@example.com";

    // The real Gemini client is replaced by a fake, so these tests need no API key or internet
    @MockitoBean
    AiClient ai;

    // Runs before each test: adds machines in different states (free, busy, reserved, broken and deactivated).
    @BeforeEach
    void setUp() {
        addCustomer(CUSTOMER);
        addMachine("AI Test Dryer Free", "DRYER", "AVAILABLE");
        addMachine("AI Test Dryer Busy", "DRYER", "IN_USE");
        addMachine("AI Test Dryer Reserved", "DRYER", "RESERVED");
        addMachine("AI Test Washer Free", "WASHER", "AVAILABLE");
        addMachine("AI Test Washer Broken", "WASHER", "OUT_OF_SERVICE");
        long deactivated = addMachine("AI Test Dryer Off", "DRYER", "AVAILABLE");
        database.sql("UPDATE machines SET active = FALSE WHERE id = :id").param("id", deactivated).update();
    }

    // Sends an AI search request as the customer.
    ResultActions search(String query) throws Exception {
        return api.perform(post("/api/ai/search")
                .with(user(CUSTOMER).roles("CUSTOMER"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"query\": \"%s\"}".formatted(query)));
    }

    @Test
    @DisplayName("UC10-01: AI search needs a signed-in customer: 401 when signed out, 403 for admins")
    void aiSearchAccess() throws Exception {
        String body = "{\"query\": \"a free dryer\"}";

        api.perform(post("/api/ai/search").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        api.perform(post("/api/ai/search").with(user("admin@example.com").roles("ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        verify(ai, never()).interpretSearch(any());
    }

    @Test
    @DisplayName("UC10-02: A valid AI answer returns only the matching machines and says what it understood")
    void validAiAnswer() throws Exception {
        when(ai.interpretSearch("a free dryer")).thenReturn(new SearchFilters("DRYER", List.of("AVAILABLE")));

        search("a free dryer")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("DRYER"))
                .andExpect(jsonPath("$.statuses[0]").value("AVAILABLE"))
                .andExpect(jsonPath("$.machines[*].type", everyItem(is("DRYER"))))
                .andExpect(jsonPath("$.machines[*].status", everyItem(is("AVAILABLE"))))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Free")))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Dryer Busy"))))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Dryer Off"))))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Washer Free"))));
    }

    @Test
    @DisplayName("UC10-03: The AI's answer is normalised: capital letters and spaces are tolerated")
    void aiAnswerIsNormalised() throws Exception {
        when(ai.interpretSearch("washers please"))
                .thenReturn(new SearchFilters(" washer ", List.of(" available ")));

        search("washers please")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("WASHER"))
                .andExpect(jsonPath("$.statuses[0]").value("AVAILABLE"))
                .andExpect(jsonPath("$.machines[*].type", everyItem(is("WASHER"))))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Washer Free")));
    }

    @Test
    @DisplayName("UC10-04: Values the AI invents are ignored instead of being used")
    void unknownValuesAreIgnored() throws Exception {
        when(ai.interpretSearch("an oven")).thenReturn(new SearchFilters("OVEN", List.of("SOMETIMES")));

        search("an oven")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").doesNotExist())
                .andExpect(jsonPath("$.statuses").isEmpty())
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Free")))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Busy")))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Washer Free")));
    }

    @Test
    @DisplayName("UC10-05: Asking for unavailable machines returns busy, reserved, broken and deactivated machines")
    void unavailableMachines() throws Exception {
        when(ai.interpretSearch("which machines are unavailable")).thenReturn(
                new SearchFilters("ANY", List.of("RESERVED", "IN_USE", "OUT_OF_SERVICE", "UNAVAILABLE")));

        search("which machines are unavailable")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").doesNotExist())
                .andExpect(jsonPath("$.machines[*].status", everyItem(not("AVAILABLE"))))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Busy")))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Reserved")))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Washer Broken")))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Off")))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Dryer Free"))))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Washer Free"))));
    }

    @Test
    @DisplayName("UC10-06: Asking for both machine types that are free returns free washers and free dryers")
    void bothMachineTypes() throws Exception {
        when(ai.interpretSearch("free washers and dryers")).thenReturn(new SearchFilters("ANY", List.of("AVAILABLE")));

        search("free washers and dryers")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").doesNotExist())
                .andExpect(jsonPath("$.machines[*].status", everyItem(is("AVAILABLE"))))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Free")))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Washer Free")))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Dryer Busy"))));
    }

    @Test
    @DisplayName("UC10-07: Asking for one specific status returns only machines with that status")
    void specificStatus() throws Exception {
        when(ai.interpretSearch("reserved dryer")).thenReturn(new SearchFilters("DRYER", List.of("RESERVED")));

        search("reserved dryer")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.machines[*].type", everyItem(is("DRYER"))))
                .andExpect(jsonPath("$.machines[*].status", everyItem(is("RESERVED"))))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Reserved")))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Dryer Busy"))))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Dryer Off"))))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Dryer Free"))));
    }

    @Test
    @DisplayName("UC10-08: Asking for several statuses returns machines with any of them")
    void severalStatuses() throws Exception {
        when(ai.interpretSearch("free or reserved dryers"))
                .thenReturn(new SearchFilters("DRYER", List.of("AVAILABLE", "RESERVED")));

        search("free or reserved dryers")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.machines[*].type", everyItem(is("DRYER"))))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Free")))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Reserved")))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Dryer Busy"))))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Dryer Off"))));
    }

    @Test
    @DisplayName("UC10-09: If the AI service is unavailable the customer gets 503 and the normal filters still work")
    void aiServiceUnavailable() throws Exception {
        when(ai.interpretSearch(any())).thenThrow(new ApplicationException(
                Reason.AI_UNAVAILABLE, "AI search is unavailable right now. Use the filters instead."));

        search("a free dryer")
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("AI search is unavailable right now. Use the filters instead."));

        api.perform(get("/api/machines").param("type", "DRYER").with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", hasItem("AI Test Dryer Free")));
    }

    @Test
    @DisplayName("UC10-10: A blank or over-long query returns 400 without calling the AI")
    void invalidQueryIsRejected() throws Exception {
        search("").andExpect(status().isBadRequest());
        search("   ").andExpect(status().isBadRequest());
        search("a".repeat(301)).andExpect(status().isBadRequest());

        verify(ai, never()).interpretSearch(any());
    }
}