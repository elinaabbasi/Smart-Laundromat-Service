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

@DisplayName("UC10: AI machine search")
class AiSearchTest extends ApiTest {
    static final String CUSTOMER = "ai.searcher@example.com";

    // The real Gemini client is replaced by a fake, so these tests need no API key or internet
    @MockitoBean
    AiClient ai;

    @BeforeEach
    void setUp() {
        addCustomer(CUSTOMER);
        addMachine("AI Test Dryer Free", "DRYER", "AVAILABLE");
        addMachine("AI Test Dryer Busy", "DRYER", "IN_USE");
        addMachine("AI Test Washer Free", "WASHER", "AVAILABLE");
    }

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
        when(ai.interpretSearch("a free dryer")).thenReturn(new SearchFilters("DRYER", true));

        search("a free dryer")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("DRYER"))
                .andExpect(jsonPath("$.availableOnly").value(true))
                .andExpect(jsonPath("$.machines[*].type", everyItem(is("DRYER"))))
                .andExpect(jsonPath("$.machines[*].status", everyItem(is("AVAILABLE"))))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Free")))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Dryer Busy"))))
                .andExpect(jsonPath("$.machines[*].name", not(hasItem("AI Test Washer Free"))));
    }

    @Test
    @DisplayName("UC10-03: The AI's answer is normalised: capital letters and spaces are tolerated, a missing flag means false")
    void aiAnswerIsNormalised() throws Exception {
        when(ai.interpretSearch("washers please")).thenReturn(new SearchFilters(" washer ", null));

        search("washers please")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("WASHER"))
                .andExpect(jsonPath("$.availableOnly").value(false))
                .andExpect(jsonPath("$.machines[*].type", everyItem(is("WASHER"))))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Washer Free")));
    }

    @Test
    @DisplayName("UC10-04: A machine type the AI invents is ignored instead of being used")
    void unknownTypeIsIgnored() throws Exception {
        when(ai.interpretSearch("an oven")).thenReturn(new SearchFilters("OVEN", null));

        search("an oven")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableOnly").value(false))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Free")))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Dryer Busy")))
                .andExpect(jsonPath("$.machines[*].name", hasItem("AI Test Washer Free")));
    }

    @Test
    @DisplayName("UC10-05: If the AI service is unavailable the customer gets 503 and the normal filters still work")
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
    @DisplayName("UC10-06: A blank or over-long query returns 400 without calling the AI")
    void invalidQueryIsRejected() throws Exception {
        search("").andExpect(status().isBadRequest());
        search("   ").andExpect(status().isBadRequest());
        search("a".repeat(301)).andExpect(status().isBadRequest());

        verify(ai, never()).interpretSearch(any());
    }
}