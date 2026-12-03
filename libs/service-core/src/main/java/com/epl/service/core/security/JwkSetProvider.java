package com.epl.service.core.security;

/**
 * Source of the public keys access tokens are verified with: {@link GrpcJwkSetProvider} (AuthService/GetJwks)
 * in every service but auth, which reads its own signing keys.
 */
@FunctionalInterface
public interface JwkSetProvider {

    /** RFC 7517 JSON Web Key Set. */
    String jwksJson();
}
