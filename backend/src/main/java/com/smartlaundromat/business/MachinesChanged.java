package com.smartlaundromat.business;

// Event: an admin added, changed, deactivated or reactivated a machine.
// LiveUpdates tells open pages, so they show the new machine list without a refresh.
public record MachinesChanged(long machineId) {}
