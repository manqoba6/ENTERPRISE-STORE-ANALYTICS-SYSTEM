package com.storeanalytics.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CategoryRepository extends JpaRepository<Category, Long> {
    Optional<Category> findByIdAndEnterpriseId(Long id, Long enterpriseId);
    Page<Category> findByEnterpriseId(Long enterpriseId, Pageable pageable);
    List<Category> findByEnterpriseIdAndIdIn(Long enterpriseId, Collection<Long> ids);
    boolean existsByEnterpriseIdAndNameIgnoreCase(Long enterpriseId, String name);
    boolean existsByEnterpriseIdAndNameIgnoreCaseAndIdNot(Long enterpriseId, String name, Long id);
}
