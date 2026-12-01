package com.storeanalytics.user;

import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<AppUser, Long> {
    Optional<AppUser> findByEmail(String email);
    boolean existsByEmail(String email);
    boolean existsByRole(Role role);
    Optional<AppUser> findByIdAndEnterpriseId(Long id, Long enterpriseId);
    Page<AppUser> findByEnterpriseId(Long enterpriseId, Pageable pageable);
}
