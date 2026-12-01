package com.storeanalytics.inventory;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface InventoryRepository extends JpaRepository<Inventory, Long>, JpaSpecificationExecutor<Inventory> {

    /** Creates the zero-balance row if it does not exist yet. Safe when two requests race to create it. */
    @Modifying
    @Query(value = "INSERT INTO inventory (enterprise_id, store_id, product_id) "
            + "VALUES (:enterpriseId, :storeId, :productId) ON CONFLICT (store_id, product_id) DO NOTHING",
            nativeQuery = true)
    int insertIfAbsent(@Param("enterpriseId") Long enterpriseId, @Param("storeId") Long storeId, @Param("productId") Long productId);

    /** Row lock (SELECT ... FOR UPDATE): concurrent changes to the same balance queue up instead of overwriting each other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inventory i where i.enterpriseId = :enterpriseId and i.storeId = :storeId and i.productId = :productId")
    Optional<Inventory> findForUpdate(@Param("enterpriseId") Long enterpriseId, @Param("storeId") Long storeId, @Param("productId") Long productId);
}
