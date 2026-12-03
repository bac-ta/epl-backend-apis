package com.epl.service.core.security;

import com.epl.auth.v1.AuthServiceGrpc;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.protobuf.Empty;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.MetadataUtils;
import jakarta.annotation.PreDestroy;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Key set and session checks of the services other than auth, asked from the auth service.
 * <p>
 * A session is checked with AuthService/GetSession, called with the caller's own token: the auth service then
 * verifies the token against iam.app_user. A valid answer is reused for {@code sessionCacheTtl}, which bounds how
 * long a revoked token keeps working in this service. When the auth service cannot be reached the call fails
 * (UNAVAILABLE): no token is accepted unchecked.
 */
public class GrpcAuthClient implements JwkSetProvider, SessionValidator {

    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final ManagedChannel channel;
    private final AuthServiceGrpc.AuthServiceBlockingStub stub;
    private final Duration deadline;
    private final Cache<SessionKey, Boolean> validSessions;

    public GrpcAuthClient(String authTarget, Duration deadline, Duration sessionCacheTtl) {
        this.channel = NettyChannelBuilder.forTarget(authTarget).usePlaintext().build();
        this.stub = AuthServiceGrpc.newBlockingStub(channel);
        this.deadline = deadline;
        this.validSessions = Caffeine.newBuilder()
                .maximumSize(50_000)
                .expireAfterWrite(sessionCacheTtl)
                .build();
    }

    @Override
    public String jwksJson() {
        return stub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)
                .getJwks(Empty.getDefaultInstance())
                .getJwksJson();
    }

    @Override
    public void validate(Principal principal, String accessToken) {
        var key = new SessionKey(principal.userId(), principal.tokenVersion());
        if (validSessions.getIfPresent(key) != null) {
            return;
        }
        var headers = new Metadata();
        headers.put(AUTHORIZATION, "Bearer " + accessToken);
        try {
            stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                    .withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)
                    .getSession(Empty.getDefaultInstance());
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() == Status.Code.UNAUTHENTICATED) {
                throw Status.UNAUTHENTICATED.withDescription("The session has ended; sign in again").asRuntimeException();
            }
            throw Status.UNAVAILABLE.withDescription("Cannot check the session now").withCause(e).asRuntimeException();
        }
        validSessions.put(key, Boolean.TRUE);
    }

    @PreDestroy
    public void shutdown() throws InterruptedException {
        channel.shutdown();
        if (!channel.awaitTermination(5, TimeUnit.SECONDS)) {
            channel.shutdownNow();
        }
    }

    private record SessionKey(String userId, int tokenVersion) {
    }
}
