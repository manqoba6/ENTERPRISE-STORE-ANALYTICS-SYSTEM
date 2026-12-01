package com.storeanalytics.inventory;

public enum MovementType {
    SALE,        // written by the sales module only (Phase 6)
    RESTOCK,     // stock received: quantity must be positive
    ADJUSTMENT,  // stock count correction, loss or damage: any non-zero quantity, note required
    RETURN       // customer return: quantity must be positive
}
