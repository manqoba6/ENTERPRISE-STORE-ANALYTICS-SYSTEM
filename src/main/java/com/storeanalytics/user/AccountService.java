package com.storeanalytics.user;

import com.storeanalytics.enterprise.EnterpriseRepository;
import com.storeanalytics.enterprise.EnterpriseStatus;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Single place that decides whether an account may be used: the user must be active and, unless
 * a Platform Administrator, belong to an enterprise that is ACTIVE. Used at login and on every request,
 * so deactivating a user or suspending an enterprise takes effect immediately, even for tokens already issued.
 */
@Service
@Transactional(readOnly = true)
public class AccountService {

    private final UserRepository users;
    private final EnterpriseRepository enterprises;

    public AccountService(UserRepository users, EnterpriseRepository enterprises) {
        this.users = users;
        this.enterprises = enterprises;
    }

    public Optional<AppUser> findUsableById(Long id) {
        return users.findById(id).filter(this::isUsable);
    }

    public Optional<AppUser> findUsableByEmail(String email) {
        return users.findByEmail(email.trim().toLowerCase(Locale.ROOT)).filter(this::isUsable);
    }

    /** The account with this email even if it is inactive or suspended; for audit entries only, never for authentication. */
    public Optional<AppUser> findByEmail(String email) {
        return users.findByEmail(email.trim().toLowerCase(Locale.ROOT));
    }

    private boolean isUsable(AppUser user) {
        if (!user.isActive()) {
            return false;
        }
        return user.getEnterpriseId() == null
                || enterprises.existsByIdAndStatus(user.getEnterpriseId(), EnterpriseStatus.ACTIVE);
    }
}
