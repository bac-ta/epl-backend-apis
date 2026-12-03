package com.epl.auth.services;

import com.epl.auth.configurations.AuthProperties;
import com.epl.auth.repositories.AppUserRepository;
import com.epl.auth.v1.CreateUserRequest;
import com.epl.auth.v1.User;
import com.epl.auth.v1.UserType;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Creates the first user ({@code epl.auth.bootstrap-admin}) while iam.app_user is empty, so someone can sign in
 * and create the others; it is a platform administrator. The password must be changed at first login.
 * When users exist but none is a platform administrator, the bootstrap user (if it exists) becomes one.
 */
@RequiredArgsConstructor
@Component
@Profile("!migrate")
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger logger = LoggerFactory.getLogger(AdminBootstrap.class);

    private final AppUserRepository userRepository;
    private final UserService userService;
    private final AuthProperties authProperties;

    @Override
    public void run(ApplicationArguments args) {
        var properties = authProperties.bootstrapAdmin();
        if (userRepository.count() == 0) {
            if (properties.password() == null || properties.password().isBlank()) {
                return;
            }
            userService.create(CreateUserRequest.newBuilder()
                    .setUser(User.newBuilder()
                            .setUsername(properties.username())
                            .setDisplayName("Administrator")
                            .setType(UserType.USER_TYPE_INTERNAL))
                    .setInitialPassword(properties.password())
                    .build());
            promote(properties.username());
            logger.warn("Created the bootstrap user '{}'; change its password at first login", properties.username());
        } else if (!userRepository.existsByPlatformAdminTrue()) {
            // databases created before iam/V8: nobody could manage users any more
            if (promote(properties.username())) {
                logger.warn("No platform administrator: made the bootstrap user '{}' one", properties.username());
            } else {
                logger.error("No platform administrator and no user '{}': set iam.app_user.platform_admin with SQL",
                        properties.username());
            }
        }
    }

    private boolean promote(String username) {
        return userRepository.findByUsernameIgnoreCase(username).map(user -> {
            user.setPlatformAdmin(true);
            userRepository.save(user);
            return true;
        }).orElse(false);
    }
}
