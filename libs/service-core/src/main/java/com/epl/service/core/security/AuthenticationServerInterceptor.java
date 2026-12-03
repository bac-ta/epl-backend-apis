package com.epl.service.core.security;

import com.epl.service.core.RequestContextServerInterceptor;
import io.grpc.Contexts;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;

/**
 * Authenticates and authorizes every call before the request context is built (database/README.md, sections 2-3):
 * <ol>
 *     <li>the method's {@link AccessRule}; a public method goes through without a token,</li>
 *     <li>{@code authorization: Bearer <JWT>} verified against the auth service's keys,</li>
 *     <li>the token is not revoked ({@code tv}, user status: {@link SessionValidator}),</li>
 *     <li>a token that must change its password reaches only the password change,</li>
 *     <li>the requested tenant (x-company / x-warehouse / x-customer) is covered by a grant with an allowed role.</li>
 * </ol>
 * The backends do not trust the gateway for any of this: the tenant headers and the user come from the caller,
 * the grants and the user from the verified token only.
 */
public class AuthenticationServerInterceptor implements ServerInterceptor {

    private static final Logger logger = LoggerFactory.getLogger(AuthenticationServerInterceptor.class);
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private static final String BEARER = "bearer ";

    /** What a token that must change its password may still call. */
    private static final Set<String> PASSWORD_CHANGE_METHODS = Set.of(
            "epl.auth.v1.UserService/ChangePassword",
            "epl.auth.v1.UserService/GetUser",
            "epl.auth.v1.AuthService/GetSession",
            "epl.auth.v1.AuthService/Logout");

    private final AccessRules rules;
    private final AccessTokenVerifier verifier;
    private final SessionValidator sessions;

    public AuthenticationServerInterceptor(AccessRules rules, AccessTokenVerifier verifier, SessionValidator sessions) {
        this.rules = rules;
        this.verifier = verifier;
        this.sessions = sessions;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                                                                 ServerCallHandler<ReqT, RespT> next) {
        var method = call.getMethodDescriptor().getFullMethodName();
        var rule = rules.ruleFor(method);
        if (rule.level() == AccessRule.Level.PUBLIC) {
            return next.startCall(call, headers);
        }
        Principal principal;
        String token;
        try {
            token = bearerToken(headers);
            principal = authorize(method, rule, headers, token);
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() == Status.Code.PERMISSION_DENIED) {
                logger.info("Denied {}: {}", method, e.getStatus().getDescription());
            }
            call.close(e.getStatus(), new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        var context = io.grpc.Context.current().withValues(Principal.KEY, principal, CallerToken.KEY, token);
        return Contexts.interceptCall(context, call, headers, next);
    }

    private Principal authorize(String method, AccessRule rule, Metadata headers, String token) {
        var principal = verifier.verify(token);
        sessions.validate(principal, token);

        if (principal.mustChangePassword() && !PASSWORD_CHANGE_METHODS.contains(method)) {
            throw denied("The password must be changed first");
        }

        var company = blankToNull(headers.get(RequestContextServerInterceptor.COMPANY));
        var warehouse = company == null ? null : blankToNull(headers.get(RequestContextServerInterceptor.WAREHOUSE));
        var customer = warehouse == null ? null : blankToNull(headers.get(RequestContextServerInterceptor.CUSTOMER));
        var roles = new HashSet<String>();
        var covered = false;
        if (company != null) {
            for (var grant : principal.grants()) {
                if (grant.covers(company, warehouse, customer)) {
                    covered = true;
                    roles.addAll(grant.roles());
                }
            }
            // a tenant the caller has no grant for is never reachable, whatever the method
            if (!covered) {
                throw denied("No access to " + company + "/" + orAny(warehouse) + "/" + orAny(customer));
            }
        }
        principal = principal.withRoles(roles);

        switch (rule.level()) {
            case AUTHENTICATED -> {
            }
            case PLATFORM_ADMIN -> {
                if (!principal.platformAdmin()) {
                    throw denied("Only a platform administrator may call " + method);
                }
            }
            case TENANT -> {
                if (company == null) {
                    if (!rule.roles().isEmpty() || !AccessRules.isRead(method)) {
                        throw denied("x-company, x-warehouse and x-customer metadata are required for " + method);
                    }
                } else if (!rule.roles().isEmpty() && rule.roles().stream().noneMatch(roles::contains)) {
                    throw denied("Role " + String.join(" or ", rule.roles().stream().sorted().toList())
                            + " is required for " + method);
                }
            }
            case PUBLIC -> throw new IllegalStateException("handled before");
        }
        return principal;
    }

    private static String bearerToken(Metadata headers) {
        var value = headers.get(AUTHORIZATION);
        if (value == null || value.length() <= BEARER.length() || !value.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            throw Status.UNAUTHENTICATED.withDescription("An access token is required").asRuntimeException();
        }
        return value.substring(BEARER.length()).trim();
    }

    private static StatusRuntimeException denied(String message) {
        return Status.PERMISSION_DENIED.withDescription(message).asRuntimeException();
    }

    private static String orAny(String code) {
        return code == null ? "-" : code;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
