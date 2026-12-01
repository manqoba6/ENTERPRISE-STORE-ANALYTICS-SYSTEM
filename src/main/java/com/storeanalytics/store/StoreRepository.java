package com.storeanalytics.store;

import java.util.Collection;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StoreRepository extends JpaRepository<Store, Long> {
    Optional<Store> findByIdAndEnterpriseId(Long id, Long enterpriseId);
    boolean existsByEnterpriseIdAndStoreCode(Long enterpriseId, String storeCode);
    java.util.List<Store> findAllByEnterpriseId(Long enterpriseId);
    Optional<Store> findByEnterpriseIdAndStoreCode(Long enterpriseId, String storeCode);
    Page<Store> findByEnterpriseId(Long enterpriseId, Pageable pageable);
    Page<Store> findByEnterpriseIdAndIdIn(Long enterpriseId, Collection<Long> ids, Pageable pageable);

    /**
     * Receipt numbering: increments the store's counter, then reads it back. The UPDATE keeps a row lock until
     * the sale transaction ends, so numbers are unique and, because a failed sale rolls the counter back, gap-free.
     */
    @Modifying
    @Query(value = "UPDATE stores SET last_sale_number = last_sale_number + 1 WHERE id = :storeId AND enterprise_id = :enterpriseId",
            nativeQuery = true)
    int incrementSaleSequence(@Param("storeId") Long storeId, @Param("enterpriseId") Long enterpriseId);

    @Query(value = "SELECT last_sale_number FROM stores WHERE id = :storeId AND enterprise_id = :enterpriseId", nativeQuery = true)
    Long currentSaleSequence(@Param("storeId") Long storeId, @Param("enterpriseId") Long enterpriseId);
}
