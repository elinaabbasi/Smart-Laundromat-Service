package com.smartlaundromat.model;

// What Spring Security needs to sign someone in.
public record AccountCredentials(String email, String passwordHash, String role) {}
