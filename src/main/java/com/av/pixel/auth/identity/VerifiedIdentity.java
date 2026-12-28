package com.av.pixel.auth.identity;

/** A person as confirmed by Apple or Google themselves. Never built from what the app says. */
public record VerifiedIdentity(Provider provider, String subject, String email, String name) {

    public enum Provider { APPLE, GOOGLE }
}
