package com.epl.service.core.security;

/**
 * Checks that a verified token was not revoked since it was issued: its {@code tv} still equals
 * iam.app_user.token_version (bumped by a password change, a status change, a grant change and "log out
 * everywhere") and the user is still active. Throws UNAUTHENTICATED otherwise.
 */
@FunctionalInterface
public interface SessionValidator {

    void validate(Principal principal, String accessToken);
}
