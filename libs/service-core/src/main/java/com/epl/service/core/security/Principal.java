package com.epl.service.core.security;

import io.grpc.Context;

import java.util.List;
import java.util.Set;

/**
 * The verified caller of a gRPC call, built from its access token by {@link AuthenticationServerInterceptor}.
 * {@link #roles()} are the roles of the grants covering the requested tenant (x-company / x-warehouse / x-customer),
 * empty when no tenant was requested.
 *
 * @param userId             {@code sub}: id of iam.app_user
 * @param username           {@code usr}
 * @param type               {@code typ}: INTERNAL, CUSTOMER or SYSTEM
 * @param tokenVersion       {@code tv}: must equal app_user.token_version, else the token was revoked
 * @param platformAdmin      {@code adm}: may manage the tenant registry, users and roles (not tenant data)
 * @param mustChangePassword {@code pwc}: may only change the password, until signing in again
 * @param grants             {@code grants}
 */
public record Principal(String userId, String username, String type, int tokenVersion,
                        boolean platformAdmin, boolean mustChangePassword,
                        List<Grant> grants, Set<String> roles) {

    static final Context.Key<Principal> KEY = Context.key("epl.principal");

    public Principal {
        grants = List.copyOf(grants);
        roles = Set.copyOf(roles);
    }

    /** The caller of the current gRPC call; null outside a call or for a public method. */
    public static Principal current() {
        return KEY.get();
    }

    /** True when the caller is this user or a platform administrator. */
    public static boolean isSelfOrPlatformAdmin(String userId) {
        var principal = current();
        return principal != null && (principal.platformAdmin() || principal.userId().equalsIgnoreCase(userId));
    }

    Principal withRoles(Set<String> effectiveRoles) {
        return new Principal(userId, username, type, tokenVersion, platformAdmin, mustChangePassword, grants, effectiveRoles);
    }

    /**
     * One entry of the {@code grants} claim; {@code "*"} = every warehouse / customer of the company.
     */
    public record Grant(String company, String warehouse, String customer, Set<String> roles) {

        public static final String ANY = "*";

        public Grant {
            roles = Set.copyOf(roles);
        }

        /**
         * True when this grant reaches the requested scope. A level that is not requested (null) is reached only
         * by {@code "*"}: a grant on one customer does not reach warehouse-wide data.
         */
        public boolean covers(String companyCode, String warehouseCode, String customerCode) {
            return company.equals(companyCode)
                    && matches(warehouse, warehouseCode)
                    && matches(customer, customerCode);
        }

        private static boolean matches(String granted, String requested) {
            return ANY.equals(granted) || granted.equals(requested);
        }
    }
}
