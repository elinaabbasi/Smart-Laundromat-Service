package com.smartlaundromat.business;

import java.util.List;

// The business layer only knows this interface, so tests can swap in a fake AI.
public interface AiClient {
    // Turns a sentence such as "a free dryer" into search filters.
    SearchFilters interpretSearch(String question);

    // What the AI says the customer wants.
    // type: "WASHER" or "DRYER". Anything else means either type.
    // statuses: any of AVAILABLE, RESERVED, IN_USE, OUT_OF_SERVICE, UNAVAILABLE. Empty means any status.
    // Never trust these values. The service checks them before using them.
    record SearchFilters(String type, List<String> statuses) {}
}