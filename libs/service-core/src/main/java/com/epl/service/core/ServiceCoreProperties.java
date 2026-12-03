package com.epl.service.core;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties("epl")
public record ServiceCoreProperties(@DefaultValue Tenancy tenancy, @DefaultValue Security security) {

    /**
     * @param authTarget gRPC target of the auth service (GRPC_AUTH_TARGET), e.g. dns:///auth:9101
     * @param deadline   per ResolveTenant call
     * @param cacheTtl   how long resolved ids are kept
     */
    public record Tenancy(@DefaultValue("dns:///localhost:9101") String authTarget,
                          @DefaultValue("3s") Duration deadline,
                          @DefaultValue("10m") Duration cacheTtl) {
    }

    /**
     * Verification of the access token of every call (auth service keys, at tenancy.auth-target).
     *
     * @param issuer          expected {@code iss} (JWT_ISSUER, same value as the auth service); empty = not checked
     * @param jwksCacheTtl    how long the key set fetched from AuthService/GetJwks is reused
     * @param sessionCacheTtl how long a checked session (user, token version) is trusted before it is asked again:
     *                        the longest a revoked token keeps working in a service other than auth
     */
    public record Security(String issuer,
                           @DefaultValue("5m") Duration jwksCacheTtl,
                           @DefaultValue("10s") Duration sessionCacheTtl) {
    }
}
