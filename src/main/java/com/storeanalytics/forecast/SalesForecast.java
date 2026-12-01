package com.storeanalytics.forecast;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "sales_forecasts")
public class SalesForecast {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "enterprise_id", nullable = false, updatable = false)
    private Long enterpriseId;

    @Column(name = "store_id", nullable = false, updatable = false)
    private Long storeId;

    @Column(name = "forecast_date", nullable = false, updatable = false)
    private LocalDate forecastDate;

    @Column(name = "predicted_revenue", nullable = false, updatable = false, precision = 14, scale = 2)
    private BigDecimal predictedRevenue;

    @Column(name = "lower_bound", updatable = false, precision = 14, scale = 2)
    private BigDecimal lowerBound;

    @Column(name = "upper_bound", updatable = false, precision = 14, scale = 2)
    private BigDecimal upperBound;

    @Column(name = "model_name", nullable = false, updatable = false, length = 60)
    private String modelName;

    @Column(name = "training_start_date", updatable = false)
    private LocalDate trainingStartDate;

    @Column(name = "training_end_date", updatable = false)
    private LocalDate trainingEndDate;

    @Column(name = "generated_by_user_id", updatable = false)
    private Long generatedByUserId;

    @Column(name = "generated_at", nullable = false, updatable = false)
    private Instant generatedAt;

    @PrePersist
    void onCreate() { generatedAt = Instant.now(); }

    public Long getId() { return id; }
    public Long getEnterpriseId() { return enterpriseId; }
    public void setEnterpriseId(Long enterpriseId) { this.enterpriseId = enterpriseId; }
    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public LocalDate getForecastDate() { return forecastDate; }
    public void setForecastDate(LocalDate forecastDate) { this.forecastDate = forecastDate; }
    public BigDecimal getPredictedRevenue() { return predictedRevenue; }
    public void setPredictedRevenue(BigDecimal predictedRevenue) { this.predictedRevenue = predictedRevenue; }
    public BigDecimal getLowerBound() { return lowerBound; }
    public void setLowerBound(BigDecimal lowerBound) { this.lowerBound = lowerBound; }
    public BigDecimal getUpperBound() { return upperBound; }
    public void setUpperBound(BigDecimal upperBound) { this.upperBound = upperBound; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public LocalDate getTrainingStartDate() { return trainingStartDate; }
    public void setTrainingStartDate(LocalDate trainingStartDate) { this.trainingStartDate = trainingStartDate; }
    public LocalDate getTrainingEndDate() { return trainingEndDate; }
    public void setTrainingEndDate(LocalDate trainingEndDate) { this.trainingEndDate = trainingEndDate; }
    public Long getGeneratedByUserId() { return generatedByUserId; }
    public void setGeneratedByUserId(Long generatedByUserId) { this.generatedByUserId = generatedByUserId; }
    public Instant getGeneratedAt() { return generatedAt; }
}
