package com.smartlaundromat.model;

// A machine as customers see it.
public record Machine(long id, String name, String type, String status) {
    // A machine as admins see it. active is false once it is deactivated.
    public record Details(long id, String name, String type, String status, boolean active) {}
}
