package com.smartlaundromat.presentation;

import com.smartlaundromat.business.AiSearchService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// UC10: POST /api/ai/search with {"query": "a free dryer"}
@RestController
@RequestMapping("/api/ai")
public class AiSearch {
    private final AiSearchService search;

    // Spring supplies what this class needs.
    public AiSearch(AiSearchService search) {
        this.search = search;
    }

    // Turns a sentence into search filters and returns the matching machines.
    @PostMapping("/search")
    public AiSearchService.Result search(@Valid @RequestBody SearchRequest request) {
        return search.search(request.query());
    }

    // A blank or very long request is rejected with 400 before it reaches the AI.
    public record SearchRequest(@NotBlank @Size(max = 300) String query) {}
}