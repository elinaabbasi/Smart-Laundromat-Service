package com.smartlaundromat.business;

// The business layer only knows this interface, so tests can swap in a fake AI.
public interface AiClient {
    // Turns a sentence such as "a free dryer" into search filters.
    SearchFilters interpretSearch(String question);

    // What the AI says the customer wants. Either field can be null.
    // Never trust these values. The service checks them before using them.
    record SearchFilters(String type, Boolean availableOnly) {}
}