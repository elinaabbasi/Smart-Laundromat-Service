package com.smartlaundromat.business;

import java.util.List;
import java.util.Locale;

import com.smartlaundromat.business.ApplicationException.Reason;
import com.smartlaundromat.model.Machine;
import com.smartlaundromat.dataaccess.MachineRepository;

import org.springframework.stereotype.Service;

// Business rules for browsing machines.
@Service
public class MachineService {
    private final MachineRepository machines;

    // Spring supplies what this class needs.
    public MachineService(MachineRepository machines) {
        this.machines = machines;
    }

    // Lists machines. Can filter by type (WASHER or DRYER) and by availability.
    public List<Machine> listMachines(String type, boolean availableOnly) {
        // No type given, so list both washers and dryers.
        if (type == null || type.isBlank()) {
            return machines.findMachines(null, availableOnly);
        }

        // Only WASHER and DRYER are valid types.
        String machineType = type.strip().toUpperCase(Locale.ROOT);
        if (!machineType.equals("WASHER") && !machineType.equals("DRYER")) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Invalid machine type.");
        }
        return machines.findMachines(machineType, availableOnly);
    }

    // Finds one machine, or throws a not-found error.
    public Machine getMachine(long id) {
        return machines.findMachine(id).orElseThrow(MachineService::machineNotFound);
    }

    // Shared not-found error, also used by the other services.
    static ApplicationException machineNotFound() {
        return new ApplicationException(Reason.NOT_FOUND, "Machine not found.");
    }
}
