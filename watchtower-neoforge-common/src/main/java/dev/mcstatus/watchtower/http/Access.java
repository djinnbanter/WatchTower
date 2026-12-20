package dev.mcstatus.watchtower.http;

public enum Access {
    PUBLIC,
    SIGNED_IN,
    FULL_SESSION,
    ROLE_ADMIN,
    ROLE_OWNER,
    CAPABILITY,
    TOKEN
}
