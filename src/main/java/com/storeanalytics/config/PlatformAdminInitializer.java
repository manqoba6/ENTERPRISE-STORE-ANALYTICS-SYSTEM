package com.storeanalytics.config;

import com.storeanalytics.user.AppUser;
import com.storeanalytics.user.Role;
import com.storeanalytics.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/** Creates the first Platform Administrator on startup if none exists and credentials are configured. */
@Component
public class PlatformAdminInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PlatformAdminInitializer.class);

    private final PlatformAdminProperties props;
    private final UserRepository users;
    private final PasswordEncoder encoder;

    public PlatformAdminInitializer(PlatformAdminProperties props, UserRepository users, PasswordEncoder encoder) {
        this.props = props;
        this.users = users;
        this.encoder = encoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (isBlank(props.email()) || isBlank(props.password())) {
            log.info("No platform administrator credentials configured; skipping bootstrap.");
            return;
        }
        if (users.existsByRole(Role.PLATFORM_ADMIN)) {
            return;
        }
        AppUser admin = new AppUser();
        admin.setFullName(isBlank(props.fullName()) ? "Platform Administrator" : props.fullName());
        admin.setEmail(props.email().trim().toLowerCase());
        admin.setPasswordHash(encoder.encode(props.password()));
        admin.setRole(Role.PLATFORM_ADMIN);
        admin.setActive(true);
        users.save(admin);
        log.info("Created platform administrator {}", admin.getEmail());
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
