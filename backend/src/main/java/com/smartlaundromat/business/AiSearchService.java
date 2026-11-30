package com.smartlaundromat.business;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.smartlaundromat.model.Machine;

import org.springframework.stereotype.Service;

// UC10: AI search.
// The AI only turns a sentence into a machine type and a list of statuses.
// This class checks them, then runs the same read-only machine search the dropdowns use.
@Service
public class AiSearchService {
    // The only statuses a machine can show. Anything else the AI says is ignored.
    private static final Set<String> STATUSES =
            Set.of("AVAILABLE", "RESERVED", "IN_USE", "OUT_OF_SERVICE", "UNAVAILABLE");

    private final AiClient ai;
    private final MachineService machines;

    // Spring supplies what this class needs.
    public AiSearchService(AiClient ai, MachineService machines) {
        this.ai = ai;
        this.machines = machines;
    }

    // Asks the AI what the customer wants, then returns the matching machines.
    public Result search(String question) {
        AiClient.SearchFilters answer = ai.interpretSearch(question.strip());

        // The AI's answer is untrusted. Keep only values we recognise. Anything else means "no preference".
        String type = answer == null ? null : allowedType(answer.type());
        List<String> statuses = answer == null ? List.of() : allowedStatuses(answer.statuses());

        // The customer's own text never reaches the database, only the checked values do.
        List<Machine> found = machines.listMachines(type, false);
        if (!statuses.isEmpty()) {
            found = found.stream().filter(machine -> statuses.contains(machine.status())).toList();
        }
        return new Result(type, statuses, found);
    }

    // Returns WASHER or DRYER, or null if the AI said anything else.
    private static String allowedType(String value) {
        if (value == null) {
            return null;
        }
        String candidate = value.strip().toUpperCase(Locale.ROOT);
        return candidate.equals("WASHER") || candidate.equals("DRYER") ? candidate : null;
    }

    // Keeps the known statuses (tidied up, without duplicates) and drops everything else.
    private static List<String> allowedStatuses(List<String> values) {
        if (values == null) {
            return List.of();
        }
        Set<String> kept = new LinkedHashSet<>();
        for (String value : values) {
            if (value != null) {
                String candidate = value.strip().toUpperCase(Locale.ROOT);
                if (STATUSES.contains(candidate)) {
                    kept.add(candidate);
                }
            }
        }
        return List.copyOf(kept);
    }

    // What the page shows: what the AI understood, plus the matching machines.
    public record Result(String type, List<String> statuses, List<Machine> machines) {}
}