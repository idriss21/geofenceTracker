package geofence.security;

import geofence.domain.Role;

/**
 * A loaded user. {@code passwordHash} is a bcrypt hash; the cleartext password
 * is never retained beyond {@link UsersFileLoader}.
 */
public record AuthUser(String username, Role role, String passwordHash) {
}
