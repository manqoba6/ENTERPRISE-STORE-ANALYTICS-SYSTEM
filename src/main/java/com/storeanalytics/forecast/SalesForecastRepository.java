package com.storeanalytics.forecast;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SalesForecastRepository extends JpaRepository<SalesForecast, Long> {
}
