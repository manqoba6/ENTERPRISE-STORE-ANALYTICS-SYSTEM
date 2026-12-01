package com.storeanalytics.store;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StoreUserRepository extends JpaRepository<StoreUser, Long> {

    boolean existsByStoreIdAndUserId(Long storeId, Long userId);

    Optional<StoreUser> findByStoreIdAndUserIdAndEnterpriseId(Long storeId, Long userId, Long enterpriseId);

    List<StoreUser> findByStoreIdAndEnterpriseId(Long storeId, Long enterpriseId);

    @Query("select su.storeId from StoreUser su where su.userId = :userId and su.enterpriseId = :enterpriseId")
    Set<Long> findStoreIdsByUser(@Param("userId") Long userId, @Param("enterpriseId") Long enterpriseId);
}
