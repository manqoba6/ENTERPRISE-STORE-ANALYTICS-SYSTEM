package com.storeanalytics.security;

import com.storeanalytics.user.Role;

/** The authenticated principal. Enterprise and role come from the database, never from the client. */
public record AuthenticatedUser(Long userId, Long enterpriseId, Role role, String email) {
}
