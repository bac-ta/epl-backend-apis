package com.epl.service.core.test;

import com.epl.service.core.security.JwkSetProvider;
import com.epl.service.core.security.Principal;
import com.epl.service.core.security.SessionValidator;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import io.grpc.Status;
import org.springframework.context.ApplicationContext;

import java.text.ParseException;
import java.util.ArrayList;

/**
 * Trusts {@link TestTokens} besides the service's own key set and session check: the auth service still verifies
 * the tokens it issued (login tests) against its keys and iam.app_user. Other beans are looked up at call time,
 * this one being the {@code @Primary} of both types.
 */
public class TestAuthentication implements JwkSetProvider, SessionValidator {

    private final ApplicationContext context;

    public TestAuthentication(ApplicationContext context) {
        this.context = context;
    }

    @Override
    public String jwksJson() {
        try {
            var keys = new ArrayList<JWK>(JWKSet.parse(TestTokens.jwksJson()).getKeys());
            for (var provider : context.getBeansOfType(JwkSetProvider.class).values()) {
                if (provider != this) {
                    keys.addAll(JWKSet.parse(provider.jwksJson()).getKeys());
                }
            }
            return new JWKSet(keys).toString(true);
        } catch (ParseException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void validate(Principal principal, String accessToken) {
        if (TestTokens.issued(principal.userId())) {
            return;
        }
        var others = context.getBeansOfType(SessionValidator.class).values().stream().filter(v -> v != this).toList();
        if (others.isEmpty()) {
            throw Status.UNAUTHENTICATED.withDescription("Unknown session").asRuntimeException();
        }
        others.forEach(validator -> validator.validate(principal, accessToken));
    }
}
