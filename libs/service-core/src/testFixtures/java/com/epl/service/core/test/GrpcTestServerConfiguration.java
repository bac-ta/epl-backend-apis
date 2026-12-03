package com.epl.service.core.test;

import com.epl.grpc.server.services.GrpcFinderService;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.io.IOException;

/**
 * {@code @Import} in the auth service's tests: in-process gRPC server, and {@link TestTokens} accepted next to the
 * tokens the service verifies itself (auth resolves tenants itself).
 */
@TestConfiguration(proxyBeanMethods = false)
public class GrpcTestServerConfiguration {

    @Bean
    public GrpcTestServer grpcTestServer(GrpcFinderService finder) throws IOException {
        return new GrpcTestServer(finder);
    }

    @Bean
    @Primary
    public TestAuthentication testAuthentication(ApplicationContext context) {
        return new TestAuthentication(context);
    }
}
