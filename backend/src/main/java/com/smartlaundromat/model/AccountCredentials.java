package com.smartlaundromat.model;

// What Spring Security needs to sign someone in. active is false for a disabled account.
public record AccountCredentials(String email, String passwordHash, String role, boolean active) {}
