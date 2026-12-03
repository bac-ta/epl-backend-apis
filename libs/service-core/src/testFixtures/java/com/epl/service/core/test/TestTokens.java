package com.epl.service.core.test;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Access tokens for tests, shaped like the auth service's (AuthenticationService#claims) and signed with a key
 * of this test JVM. {@link TestAuthentication} trusts the key and the sessions of these tokens.
 * <pre>{@code
 * var token = TestTokens.user("clerk").grant("C001", "WH01", "CUST01", "WMS_OPERATOR").build();
 * var stub = ArrivalServiceGrpc.newBlockingStub(grpc.channel(token, "C001", "WH01", "CUST02"));
 * }</pre>
 */
public final class TestTokens {

    public static final String ISSUER = "epl-auth";
    /** The default test user: platform administrator, every role on every warehouse / customer of C001. */
    public static final String TESTER = "tester";

    private static final ECKey KEY = generate();
    private static final Set<String> ISSUED_USER_IDS = ConcurrentHashMap.newKeySet();
    private static volatile String tester;

    private TestTokens() {
    }

    public static String tester() {
        if (tester == null) {
            tester = user(TESTER)
                    .platformAdmin()
                    .grant(EplTestDatabase.COMPANY, "*", "*",
                            "WMS_ADMIN", "WMS_SUPERVISOR", "WMS_OPERATOR", "WMS_BILLING", "SYSTEM_BATCH")
                    .build();
        }
        return tester;
    }

    public static Builder user(String username) {
        return new Builder(username);
    }

    public static String jwksJson() {
        return "{\"keys\":[" + KEY.toPublicJWK().toJSONString() + "]}";
    }

    /** True for a user id this class issued a token to (its session is not in iam.app_user). */
    static boolean issued(String userId) {
        return ISSUED_USER_IDS.contains(userId);
    }

    public static final class Builder {

        private final String username;
        private final List<Map<String, Object>> grants = new ArrayList<>();
        private String userId = UUID.randomUUID().toString();
        private boolean platformAdmin;
        private boolean mustChangePassword;
        private Duration ttl = Duration.ofMinutes(15);

        private Builder(String username) {
            this.username = username;
        }

        /** "*" = every warehouse / customer of the company. */
        public Builder grant(String company, String warehouse, String customer, String... roles) {
            grants.add(Map.of("c", company, "w", warehouse, "u", customer, "r", List.of(roles)));
            return this;
        }

        public Builder platformAdmin() {
            platformAdmin = true;
            return this;
        }

        public Builder mustChangePassword() {
            mustChangePassword = true;
            return this;
        }

        /** A negative duration issues an already expired token. */
        public Builder expiresIn(Duration duration) {
            ttl = duration;
            return this;
        }

        public String build() {
            var now = Instant.now();
            var claims = new JWTClaimsSet.Builder()
                    .issuer(ISSUER)
                    .subject(userId)
                    .audience("epl")
                    .issueTime(Date.from(now.minus(Duration.ofMinutes(1))))
                    .expirationTime(Date.from(now.plus(ttl)))
                    .jwtID(UUID.randomUUID().toString())
                    .claim("usr", username)
                    .claim("name", username)
                    .claim("typ", "INTERNAL")
                    .claim("tv", 0)
                    .claim("adm", platformAdmin)
                    .claim("pwc", mustChangePassword)
                    .claim("attrs", Map.of())
                    .claim("grants", grants)
                    .build();
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256)
                    .keyID(KEY.getKeyID()).type(JOSEObjectType.JWT).build(), claims);
            try {
                jwt.sign(new ECDSASigner(KEY));
            } catch (JOSEException e) {
                throw new IllegalStateException(e);
            }
            ISSUED_USER_IDS.add(userId);
            return jwt.serialize();
        }
    }

    private static ECKey generate() {
        try {
            return new ECKeyGenerator(Curve.P_256)
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.ES256)
                    .keyID("test-" + UUID.randomUUID())
                    .generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
