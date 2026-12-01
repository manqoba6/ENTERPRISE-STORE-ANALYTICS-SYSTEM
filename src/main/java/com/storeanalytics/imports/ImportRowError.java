package com.storeanalytics.imports;

import jakarta.persistence.*;

@Entity
@Table(name = "import_errors")
public class ImportRowError {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "enterprise_id", nullable = false, updatable = false)
    private Long enterpriseId;

    @Column(name = "batch_id", nullable = false, updatable = false)
    private Long batchId;

    @Column(name = "row_num", nullable = false, updatable = false)
    private int rowNum;

    @Column(name = "sale_ref", updatable = false, length = 100)
    private String saleRef;

    @Column(nullable = false, updatable = false, length = 500)
    private String message;

    public ImportRowError() {
    }

    public ImportRowError(Long enterpriseId, Long batchId, int rowNum, String saleRef, String message) {
        this.enterpriseId = enterpriseId;
        this.batchId = batchId;
        this.rowNum = rowNum;
        this.saleRef = saleRef;
        this.message = message.length() > 500 ? message.substring(0, 500) : message;
    }

    public Long getId() { return id; }
    public Long getEnterpriseId() { return enterpriseId; }
    public Long getBatchId() { return batchId; }
    public int getRowNum() { return rowNum; }
    public String getSaleRef() { return saleRef; }
    public String getMessage() { return message; }
}
