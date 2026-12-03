package com.epl.auth.grpc;

import com.epl.auth.services.AuthenticationService;
import com.epl.auth.services.SigningKeyService;
import com.epl.auth.v1.AuthServiceGrpc;
import com.epl.auth.v1.JwksResponse;
import com.epl.auth.v1.LoginRequest;
import com.epl.auth.v1.LogoutRequest;
import com.epl.auth.v1.RefreshRequest;
import com.epl.auth.v1.Session;
import com.epl.auth.v1.TokenResponse;
import com.epl.grpc.server.models.annotations.GrpcServer;
import com.epl.service.core.GrpcCalls;
import com.epl.service.core.security.Principal;
import com.google.protobuf.Empty;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;

/**
 * gRPC endpoint epl.auth.v1.AuthService (contract: proto/src/main/proto/epl/auth/v1/auth.proto).
 * Login, Refresh, Logout and GetJwks need no token (libs/service-core AccessRules); GetSession needs one.
 */
@RequiredArgsConstructor
@GrpcServer(AuthServiceGrpc.class)
public class AuthGrpcServer extends AuthServiceGrpc.AuthServiceImplBase {

    private final AuthenticationService authenticationService;
    private final SigningKeyService signingKeyService;

    @Override
    public void login(LoginRequest request, StreamObserver<TokenResponse> responseObserver) {
        GrpcCalls.unary(responseObserver, () -> authenticationService.login(request));
    }

    @Override
    public void refresh(RefreshRequest request, StreamObserver<TokenResponse> responseObserver) {
        GrpcCalls.unary(responseObserver, () -> authenticationService.refresh(request));
    }

    @Override
    public void logout(LogoutRequest request, StreamObserver<Empty> responseObserver) {
        GrpcCalls.unaryEmpty(responseObserver, () -> authenticationService.logout(request));
    }

    /** The interceptor already verified the token and its session; this only reports them. */
    @Override
    public void getSession(Empty request, StreamObserver<Session> responseObserver) {
        GrpcCalls.unary(responseObserver, () -> {
            var principal = Principal.current();
            return Session.newBuilder()
                    .setUserId(principal.userId())
                    .setUsername(principal.username())
                    .setTokenVersion(principal.tokenVersion())
                    .setPlatformAdmin(principal.platformAdmin())
                    .setMustChangePassword(principal.mustChangePassword())
                    .build();
        });
    }

    @Override
    public void getJwks(Empty request, StreamObserver<JwksResponse> responseObserver) {
        GrpcCalls.unary(responseObserver, () -> JwksResponse.newBuilder().setJwksJson(signingKeyService.jwksJson()).build());
    }
}
