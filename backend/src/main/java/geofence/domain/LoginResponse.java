package geofence.domain;

/** {@code POST /api/v1/auth/login} 200 body. */
public record LoginResponse(
        String accessToken,
        String tokenType,
        long expiresInSec,
        User user) {

    public record User(String username, Role role) {
    }
}
