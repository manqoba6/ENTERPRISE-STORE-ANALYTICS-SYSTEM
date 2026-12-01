package com.storeanalytics.auth;

import com.storeanalytics.user.AppUser;

/**
 * Delivers a password-reset token to a user. The default implementation only logs. For production, provide
 * an email (or SMS) implementation and mark it @Primary.
 */
public interface PasswordResetNotifier {

    void sendResetLink(AppUser user, String token);
}
