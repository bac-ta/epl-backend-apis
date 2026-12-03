package com.epl.auth.services;

import com.epl.auth.repositories.AppUserRepository;
import com.epl.service.core.security.JwkSetProvider;
import com.epl.service.core.security.Principal;
import com.epl.service.core.security.SessionValidator;
import io.grpc.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The auth service verifies tokens with its own signing keys and checks sessions against its own table, on every
 * call and without a cache: a revoked token stops working here at once (other services cache the answer briefly).
 */
@RequiredArgsConstructor
@Component
public class LocalAuthenticationSupport implements JwkSetProvider, SessionValidator {

    private final SigningKeyService signingKeyService;
    private final AppUserRepository userRepository;

    @Override
    public String jwksJson() {
        return signingKeyService.jwksJson();
    }

    @Override
    public void validate(Principal principal, String accessToken) {
        UUID userId;
        try {
            userId = UUID.fromString(principal.userId());
        } catch (IllegalArgumentException e) {
            throw ended();
        }
        var current = userRepository.findActiveTokenVersion(userId);
        if (current.isEmpty() || current.get() != principal.tokenVersion()) {
            throw ended();
        }
    }

    private static RuntimeException ended() {
        return Status.UNAUTHENTICATED.withDescription("The session has ended; sign in again").asRuntimeException();
    }
}
