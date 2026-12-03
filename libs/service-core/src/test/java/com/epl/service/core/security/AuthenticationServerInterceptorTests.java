package com.epl.service.core.security;

import com.epl.service.core.RequestContext;
import com.epl.service.core.RequestContextServerInterceptor;
import com.epl.service.core.test.TestTokens;
import com.google.protobuf.Empty;
import io.grpc.CallOptions;
import io.grpc.ClientInterceptors;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.protobuf.ProtoUtils;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.ServerCalls;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The checks of every call, on stand-ins for real methods (no database: tenant ids are made up). */
class AuthenticationServerInterceptorTests {

    private static final MethodDescriptor<Empty, Empty> STOCK_SEARCH = method("epl.inventory.v1.StockService", "Search");
    private static final MethodDescriptor<Empty, Empty> STOCK_RELOCATE = method("epl.inventory.v1.StockService", "Relocate");
    private static final MethodDescriptor<Empty, Empty> STOCK_ADJUST = method("epl.inventory.v1.StockService", "Adjust");
    private static final MethodDescriptor<Empty, Empty> CREATE_COMPANY = method("epl.auth.v1.TenantService", "CreateCompany");
    private static final MethodDescriptor<Empty, Empty> CHANGE_PASSWORD = method("epl.auth.v1.UserService", "ChangePassword");
    private static final MethodDescriptor<Empty, Empty> LOGIN = method("epl.auth.v1.AuthService", "Login");

    private final AtomicReference<RequestContext> seen = new AtomicReference<>();
    private final AtomicReference<Principal> seenPrincipal = new AtomicReference<>();
    private final Set<String> revokedUsers = new HashSet<>();
    private Server server;
    private ManagedChannel channel;

    @BeforeEach
    void start() throws IOException {
        var services = new ServerServiceDefinition[]{
                service("epl.inventory.v1.StockService", STOCK_SEARCH, STOCK_RELOCATE, STOCK_ADJUST),
                service("epl.auth.v1.TenantService", CREATE_COMPANY),
                service("epl.auth.v1.UserService", CHANGE_PASSWORD),
                service("epl.auth.v1.AuthService", LOGIN)};
        SessionValidator sessions = (principal, token) -> {
            if (revokedUsers.contains(principal.username())) {
                throw Status.UNAUTHENTICATED.withDescription("revoked").asRuntimeException();
            }
        };
        var authentication = new AuthenticationServerInterceptor(AccessRules.defaults(),
                new AccessTokenVerifier(TestTokens::jwksJson, TestTokens.ISSUER, Duration.ofMinutes(5)), sessions);
        var requestContext = new RequestContextServerInterceptor((company, warehouse, customer) ->
                com.epl.auth.v1.ResolvedTenant.newBuilder()
                        .setCompanyId(UUID.randomUUID().toString())
                        .setWarehouseId(warehouse == null ? "" : UUID.randomUUID().toString())
                        .setCustomerId(customer == null ? "" : UUID.randomUUID().toString())
                        .setTenantId(customer == null ? "" : UUID.randomUUID().toString())
                        .build());
        var builder = InProcessServerBuilder.forName("authentication").directExecutor();
        for (var service : services) {
            // same order as ServiceCoreAutoConfiguration: authentication, then the request context
            builder.addService(ServerInterceptors.intercept(service, requestContext, authentication));
        }
        server = builder.build().start();
        channel = InProcessChannelBuilder.forName("authentication").directExecutor().build();
    }

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    // ---------------------------------------------------------------- 8.1: tenant headers must be covered by a grant

    @Test
    void tenantCoveredByAGrantIsServedWithTheUserOfTheToken() {
        var token = TestTokens.user("clerk").grant("C001", "WH01", "CUST01", "WMS_OPERATOR").build();

        call(STOCK_RELOCATE, token, "C001", "WH01", "CUST01", "spoofed-user");

        assertThat(seen.get().customerCode()).isEqualTo("CUST01");
        assertThat(seen.get().user()).as("x-user is ignored").isEqualTo("clerk");
        assertThat(seenPrincipal.get().roles()).containsExactly("WMS_OPERATOR");
    }

    @Test
    void otherCustomerWarehouseOrCompanyIsDenied() {
        var token = TestTokens.user("clerk").grant("C001", "WH01", "CUST01", "WMS_OPERATOR").build();

        assertDenied(() -> call(STOCK_SEARCH, token, "C001", "WH01", "CUST02", null));
        assertDenied(() -> call(STOCK_SEARCH, token, "C001", "WH02", "CUST01", null));
        assertDenied(() -> call(STOCK_SEARCH, token, "C002", "WH01", "CUST01", null));
        // a customer grant does not reach warehouse-wide data
        assertDenied(() -> call(STOCK_SEARCH, token, "C001", "WH01", null, null));
        assertThat(seen.get()).isNull();
    }

    @Test
    void wildcardGrantCoversEveryCustomerOfItsWarehouse() {
        var token = TestTokens.user("lead").grant("C001", "WH01", "*", "WMS_OPERATOR").build();

        call(STOCK_SEARCH, token, "C001", "WH01", "CUST02", null);
        call(STOCK_SEARCH, token, "C001", "WH01", null, null);

        assertDenied(() -> call(STOCK_SEARCH, token, "C001", "WH02", "CUST01", null));
    }

    @Test
    void changeWithoutTenantIsDeniedReadIsNot() {
        var token = TestTokens.user("clerk").grant("C001", "WH01", "CUST01", "WMS_OPERATOR").build();

        call(STOCK_SEARCH, token, null, null, null, null);
        assertThat(seen.get().tenantId()).isNull();

        assertDenied(() -> call(STOCK_RELOCATE, token, null, null, null, null));
    }

    // ---------------------------------------------------------------- 8.2: roles and platform administration

    @Test
    void rolesOfTheGrantDecide() {
        var viewer = TestTokens.user("shipper").grant("C001", "WH01", "CUST01", "CUSTOMER_VIEWER").build();
        var operator = TestTokens.user("clerk").grant("C001", "WH01", "CUST01", "WMS_OPERATOR").build();
        var supervisor = TestTokens.user("boss").grant("C001", "WH01", "*", "WMS_SUPERVISOR").build();

        call(STOCK_SEARCH, viewer, "C001", "WH01", "CUST01", null);
        assertDenied(() -> call(STOCK_RELOCATE, viewer, "C001", "WH01", "CUST01", null));

        call(STOCK_RELOCATE, operator, "C001", "WH01", "CUST01", null);
        assertDenied(() -> call(STOCK_ADJUST, operator, "C001", "WH01", "CUST01", null));

        call(STOCK_ADJUST, supervisor, "C001", "WH01", "CUST01", null);
    }

    @Test
    void registryNeedsAPlatformAdministratorNotATenantAdministrator() {
        var tenantAdmin = TestTokens.user("wh-admin").grant("C001", "*", "*", "WMS_ADMIN").build();
        var platformAdmin = TestTokens.user("root").platformAdmin().build();

        assertDenied(() -> call(CREATE_COMPANY, tenantAdmin, null, null, null, null));
        call(CREATE_COMPANY, platformAdmin, null, null, null, null);
        // and a platform administrator has no tenant data without a grant
        assertDenied(() -> call(STOCK_SEARCH, platformAdmin, "C001", "WH01", "CUST01", null));
    }

    // ---------------------------------------------------------------- tokens: missing, forged, expired, revoked

    @Test
    void publicMethodNeedsNoToken() {
        call(LOGIN, null, null, null, null, null);
    }

    @Test
    void missingForgedExpiredOrRevokedTokenIsUnauthenticated() {
        var good = TestTokens.user("clerk").grant("C001", "WH01", "CUST01", "WMS_OPERATOR").build();
        var parts = good.split("\\.");
        // payload of another token, signature of this one
        var other = TestTokens.user("clerk").grant("C001", "*", "*", "WMS_ADMIN").build().split("\\.");
        var forged = parts[0] + "." + other[1] + "." + parts[2];
        var expired = TestTokens.user("clerk").grant("C001", "WH01", "CUST01", "WMS_OPERATOR")
                .expiresIn(Duration.ofMinutes(-5)).build();
        var revoked = TestTokens.user("gone").grant("C001", "WH01", "CUST01", "WMS_OPERATOR").build();
        revokedUsers.add("gone");

        assertUnauthenticated(() -> call(STOCK_SEARCH, null, "C001", "WH01", "CUST01", null));
        assertUnauthenticated(() -> call(STOCK_SEARCH, "not-a-jwt", "C001", "WH01", "CUST01", null));
        assertUnauthenticated(() -> call(STOCK_SEARCH, forged, "C001", "WH01", "CUST01", null));
        assertUnauthenticated(() -> call(STOCK_SEARCH, expired, "C001", "WH01", "CUST01", null));
        assertUnauthenticated(() -> call(STOCK_SEARCH, revoked, "C001", "WH01", "CUST01", null));
    }

    // ---------------------------------------------------------------- 8.4: password change first

    @Test
    void tokenThatMustChangeThePasswordOnlyReachesThePasswordChange() {
        var token = TestTokens.user("new-hire").platformAdmin().grant("C001", "*", "*", "WMS_ADMIN")
                .mustChangePassword().build();

        call(CHANGE_PASSWORD, token, null, null, null, null);
        assertDenied(() -> call(STOCK_SEARCH, token, "C001", "WH01", "CUST01", null));
        assertDenied(() -> call(CREATE_COMPANY, token, null, null, null, null));
    }

    // -------------------------------------------------------------------------

    private void call(MethodDescriptor<Empty, Empty> method, String token,
                      String company, String warehouse, String customer, String user) {
        seen.set(null);
        var headers = new Metadata();
        if (token != null) {
            headers.put(key("authorization"), "Bearer " + token);
        }
        put(headers, "x-company", company);
        put(headers, "x-warehouse", warehouse);
        put(headers, "x-customer", customer);
        put(headers, "x-user", user);
        var withHeaders = ClientInterceptors.intercept(channel, MetadataUtils.newAttachHeadersInterceptor(headers));
        ClientCalls.blockingUnaryCall(withHeaders, method, CallOptions.DEFAULT, Empty.getDefaultInstance());
    }

    private static void assertDenied(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(StatusRuntimeException.class,
                e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
    }

    private static void assertUnauthenticated(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(StatusRuntimeException.class,
                e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED));
    }

    @SafeVarargs
    private ServerServiceDefinition service(String name, MethodDescriptor<Empty, Empty>... methods) {
        var builder = ServerServiceDefinition.builder(name);
        for (var method : methods) {
            builder.addMethod(method, ServerCalls.asyncUnaryCall((request, observer) -> {
                seen.set(RequestContext.current());
                seenPrincipal.set(Principal.current());
                observer.onNext(Empty.getDefaultInstance());
                observer.onCompleted();
            }));
        }
        return builder.build();
    }

    private static MethodDescriptor<Empty, Empty> method(String service, String name) {
        return MethodDescriptor.<Empty, Empty>newBuilder()
                .setType(MethodDescriptor.MethodType.UNARY)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(service, name))
                .setRequestMarshaller(ProtoUtils.marshaller(Empty.getDefaultInstance()))
                .setResponseMarshaller(ProtoUtils.marshaller(Empty.getDefaultInstance()))
                .build();
    }

    private static void put(Metadata headers, String name, String value) {
        if (value != null) {
            headers.put(key(name), value);
        }
    }

    private static Metadata.Key<String> key(String name) {
        return Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER);
    }
}
