package com.storeanalytics.store;

import java.util.Set;

/**
 * Which stores a request may read. storeIds == null means every store of the enterprise (Enterprise
 * Administrator); an empty set with none == true means the user can see no store at all.
 */
public record StoreScope(Long enterpriseId, Set<Long> storeIds, boolean none) {
}
