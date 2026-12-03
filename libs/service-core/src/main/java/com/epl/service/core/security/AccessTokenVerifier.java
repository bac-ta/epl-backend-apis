package com.epl.service.core.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.JWKSetCacheRefreshEvaluator;
import com.nimbusds.jose.jwk.source.JWKSetSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;

import java.text.ParseException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Verifies an access token issued by the auth service (ES256, see database/README.md "Authentication: JWT"):
 * signature against the JWKS, {@code exp} / {@code nbf}, {@code iss} when configured, and the claims the services
 * rely on. Turns it into a {@link Principal} without effective roles.
 */
public class AccessTokenVerifier {

    private static final long JWKS_REFRESH_TIMEOUT_MS = 5_000;
    private static final int CLOCK_SKEW_SECONDS = 30;

    private final DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

    public AccessTokenVerifier(JwkSetProvider provider, String issuer, Duration jwksCacheTtl) {
        var keys = JWKSourceBuilder.create(new KeySetSource(provider))
                .cache(jwksCacheTtl.toMillis(), JWKS_REFRESH_TIMEOUT_MS)
                .build();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.ES256, keys));

        var exact = issuer == null || issuer.isBlank() ? null : new JWTClaimsSet.Builder().issuer(issuer).build();
        var verifier = new DefaultJWTClaimsVerifier<SecurityContext>(exact, Set.of("sub", "exp", "iat", "usr", "tv"));
        verifier.setMaxClockSkew(CLOCK_SKEW_SECONDS);
        processor.setJWTClaimsSetVerifier(verifier);
    }

    /** @throws StatusRuntimeException UNAUTHENTICATED for a bad token, UNAVAILABLE when the keys cannot be fetched */
    public Principal verify(String token) {
        JWTClaimsSet claims;
        try {
            claims = processor.process(token, null);
        } catch (KeySourceException e) {
            throw Status.UNAVAILABLE.withDescription("Cannot verify the access token now").withCause(e).asRuntimeException();
        } catch (ParseException | BadJOSEException | JOSEException e) {
            throw unauthenticated();
        }
        try {
            return principal(claims);
        } catch (ParseException | RuntimeException e) {
            throw unauthenticated();
        }
    }

    private static Principal principal(JWTClaimsSet claims) throws ParseException {
        var tokenVersion = claims.getIntegerClaim("tv");
        var platformAdmin = claims.getBooleanClaim("adm");
        var mustChange = claims.getBooleanClaim("pwc");
        return new Principal(
                claims.getSubject(),
                claims.getStringClaim("usr"),
                claims.getStringClaim("typ"),
                tokenVersion,
                Boolean.TRUE.equals(platformAdmin),
                Boolean.TRUE.equals(mustChange),
                grants(claims.getClaim("grants")),
                Set.of());
    }

    /** [{"c": company, "w": warehouse | "*", "u": customer | "*", "r": [roles]}] */
    private static List<Principal.Grant> grants(Object claim) {
        if (claim == null) {
            return List.of();
        }
        var grants = new ArrayList<Principal.Grant>();
        for (var item : (Collection<?>) claim) {
            var grant = (Map<?, ?>) item;
            var roles = new HashSet<String>();
            for (var role : (Collection<?>) grant.get("r")) {
                roles.add((String) role);
            }
            grants.add(new Principal.Grant(
                    (String) Objects.requireNonNull(grant.get("c")),
                    text(grant.get("w")),
                    text(grant.get("u")),
                    roles));
        }
        return grants;
    }

    private static String text(Object value) {
        return value == null ? Principal.Grant.ANY : (String) value;
    }

    private static StatusRuntimeException unauthenticated() {
        return Status.UNAUTHENTICATED.withDescription("Invalid or expired access token").asRuntimeException();
    }

    /** Caching and rate limiting are added by {@link JWKSourceBuilder}. */
    private record KeySetSource(JwkSetProvider provider) implements JWKSetSource<SecurityContext> {

        @Override
        public JWKSet getJWKSet(JWKSetCacheRefreshEvaluator refreshEvaluator, long currentTime, SecurityContext context)
                throws KeySourceException {
            try {
                return JWKSet.parse(provider.jwksJson());
            } catch (ParseException e) {
                throw new KeySourceException("Invalid JWKS from the auth service", e);
            } catch (RuntimeException e) {
                throw new KeySourceException("Cannot load the JWKS from the auth service: " + e.getMessage(), e);
            }
        }

        @Override
        public void close() {
        }
    }
}
