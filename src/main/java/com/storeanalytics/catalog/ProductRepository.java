package com.storeanalytics.catalog;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface ProductRepository extends JpaRepository<Product, Long>, JpaSpecificationExecutor<Product> {
    Optional<Product> findByIdAndEnterpriseId(Long id, Long enterpriseId);
    boolean existsByEnterpriseIdAndSku(Long enterpriseId, String sku);
    Optional<Product> findByEnterpriseIdAndSku(Long enterpriseId, String sku);
    boolean existsByEnterpriseIdAndCategoryId(Long enterpriseId, Long categoryId);
}
