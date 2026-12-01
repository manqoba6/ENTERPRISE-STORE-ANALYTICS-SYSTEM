package com.storeanalytics.imports;

public enum ImportStatus {
    PROCESSING,
    COMPLETED,   // every sale in the file was imported
    PARTIAL,     // some sales imported, some rejected
    FAILED       // nothing imported
}
