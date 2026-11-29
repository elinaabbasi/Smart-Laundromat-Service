package com.smartlaundromat.business;

import java.util.List;
import java.util.Locale;

import com.smartlaundromat.model.Machine;

import org.springframework.stereotype.Service;

// UC10: AI search
// The AI only turns a sentence into two filters
// This class checks those filters then runs the same read-only machine search the filter dropdowns use
@Service
public class AiSearchService {
    private final AiClient ai;
    private final MachineService machines;

    public AiSearchService(AiClient ai, MachineService machines) {
        this.ai = ai;
        this.machines = machines;
    }

    public Result search(String question) {
        AiClient.SearchFilters answer = ai.interpretSearch(question.strip());

        // The AI's answer is untrusted, so keep only values we recognise and ignore the rest
        String type = null;
        if (answer != null && answer.type() != null) {
            String candidate = answer.type().strip().toUpperCase(Locale.ROOT);
            if (candidate.equals("WASHER") || candidate.equals("DRYER")) {
                type = candidate;
            }
        }
        boolean availableOnly = answer != null && Boolean.TRUE.equals(answer.availableOnly());

        // The customer's own text never reaches the database. Only the two checked filters do
        return new Result(type, availableOnly, machines.listMachines(type, availableOnly));
    }

    // What the page shows: what the AI understood, plus the matching machines
    public record Result(String type, boolean availableOnly, List<Machine> machines) {}
}