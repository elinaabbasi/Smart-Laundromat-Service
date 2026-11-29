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

        // The AI's answer is untrusted. Keep only values we recognise. Anything else means "no preference".
        String type = answer == null ? null : allowed(answer.type(), "WASHER", "DRYER");
        String availability = answer == null ? null : allowed(answer.availability(), "AVAILABLE", "UNAVAILABLE");

        // The customer's own text never reaches the database. Only the checked filters do.
        List<Machine> found = machines.listMachines(type, "AVAILABLE".equals(availability));
        if ("UNAVAILABLE".equals(availability)) {
            found = found.stream().filter(machine -> !"AVAILABLE".equals(machine.status())).toList();
        }
        return new Result(type, availability, found);
    }

    // Returns the value (tidied up) if it is one of the two allowed words, otherwise null
    private static String allowed(String value, String first, String second) {
        if (value == null) {
            return null;
        }
        String candidate = value.strip().toUpperCase(Locale.ROOT);
        return candidate.equals(first) || candidate.equals(second) ? candidate : null;
    }

    // What the page shows: what the AI understood, plus the matching machines
    public record Result(String type, String availability, List<Machine> machines) {}
}