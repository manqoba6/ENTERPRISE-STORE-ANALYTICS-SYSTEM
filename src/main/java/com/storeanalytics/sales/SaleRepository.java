package com.storeanalytics.sales;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SaleRepository extends JpaRepository<Sale, Long>, JpaSpecificationExecutor<Sale> {

    Optional<Sale> findByIdAndEnterpriseId(Long id, Long enterpriseId);

    boolean existsByEnterpriseIdAndExternalRef(Long enterpriseId, String externalRef);

    /** Locks the sale so two people cannot void it at the same time. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Sale s where s.id = :id and s.enterpriseId = :enterpriseId")
    Optional<Sale> findForUpdate(@Param("id") Long id, @Param("enterpriseId") Long enterpriseId);
}
