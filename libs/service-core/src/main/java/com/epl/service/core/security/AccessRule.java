package com.epl.service.core.security;

import java.util.Set;

/**
 * What a gRPC method requires of its caller.
 *
 * @param level what kind of caller
 * @param roles for {@link Level#TENANT}: one of these roles in a grant covering the requested tenant;
 *              empty = any role there
 */
public record AccessRule(Level level, Set<String> roles) {

    public static final AccessRule PUBLIC = new AccessRule(Level.PUBLIC, Set.of());
    public static final AccessRule AUTHENTICATED = new AccessRule(Level.AUTHENTICATED, Set.of());
    public static final AccessRule PLATFORM_ADMIN = new AccessRule(Level.PLATFORM_ADMIN, Set.of());

    public AccessRule {
        roles = Set.copyOf(roles);
    }

    public static AccessRule tenant(Set<String> roles) {
        return new AccessRule(Level.TENANT, roles);
    }

    public enum Level {
        /** No token needed (sign-in, key set, calls between services). */
        PUBLIC,
        /** Any valid token; the method itself checks what the caller may see. */
        AUTHENTICATED,
        /** A token with {@code adm}: the tenant registry, users, roles and policies. */
        PLATFORM_ADMIN,
        /**
         * Tenant data. When the call names a tenant, a grant must cover it with one of the roles. A read without
         * tenant metadata is let through (Row-Level Security then shows nothing tenant-scoped); a change is not.
         */
        TENANT
    }
}
