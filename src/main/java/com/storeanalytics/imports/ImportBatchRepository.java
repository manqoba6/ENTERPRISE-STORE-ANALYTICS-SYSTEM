package com.storeanalytics.imports;

import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ImportBatchRepository extends JpaRepository<ImportBatch, Long> {
    Optional<ImportBatch> findByIdAndEnterpriseId(Long id, Long enterpriseId);
    Page<ImportBatch> findByEnterpriseId(Long enterpriseId, Pageable pageable);
    Page<ImportBatch> findByEnterpriseIdAndUploadedByUserId(Long enterpriseId, Long userId, Pageable pageable);
}
