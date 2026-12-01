package com.storeanalytics.sales;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** taxRate is added on top of the selling prices (prices are tax-exclusive). 0.15 = 15% VAT. */
@ConfigurationProperties(prefix = "app.sales")
public record SalesProperties(BigDecimal taxRate) {
}
