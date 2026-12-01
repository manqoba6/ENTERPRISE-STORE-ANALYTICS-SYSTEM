package com.storeanalytics.imports;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ImportRowErrorRepository extends JpaRepository<ImportRowError, Long> {
    List<ImportRowError> findByBatchIdAndEnterpriseIdOrderByRowNumAscIdAsc(Long batchId, Long enterpriseId);
}
