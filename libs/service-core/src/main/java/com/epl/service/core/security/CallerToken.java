package com.epl.service.core.security;

import io.grpc.Context;

import java.util.Optional;

/**
 * The verified access token of the current gRPC call, for a service that calls another service on the
 * caller's behalf (the callee then checks the caller's own grants and roles). Kept in memory only: never
 * store it or put it in an event.
 */
public final class CallerToken {

    static final Context.Key<String> KEY = Context.key("epl.access-token");

    private CallerToken() {
    }

    /** Empty outside a call and for a public method. */
    public static Optional<String> current() {
        return Optional.ofNullable(KEY.get());
    }
}
