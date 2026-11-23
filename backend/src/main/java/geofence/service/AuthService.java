package geofence.service;

import geofence.api.error.ProblemCode;
import geofence.api.error.ProblemException;
import geofence.domain.LoginResponse;
import geofence.domain.Role;
import geofence.security.AuthUser;
import geofence.security.TokenService;
import geofence.security.UserStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Verifies credentials against the bcrypt hash and issues a JWT. An unknown user
 * and a wrong password both raise the same {@code 401 UNAUTHENTICATED} so no
 * user enumeration is possible.
 *
 * <p>When {@code geofence.security.enabled=false} (dev only) credential
 * validation is skipped: any username/password — including a blank body — is
 * accepted and a token is issued for the supplied username (or a {@code dev} /
 * {@code SUPERVISOR} principal when none is supplied). Never enable this in
 * production.
 */
@Service
public class AuthService {

    private final UserStore store;
    private final TokenService tokens;
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private final boolean securityEnabled;

    public AuthService(UserStore store, TokenService tokens,
                       org.springframework.security.crypto.password.PasswordEncoder passwordEncoder,
                       @Value("${geofence.security.enabled:true}") boolean securityEnabled) {
        this.store = store;
        this.tokens = tokens;
        this.passwordEncoder = passwordEncoder;
        this.securityEnabled = securityEnabled;
    }

    public LoginResponse login(String username, String password) {
        if (!securityEnabled) {
            // Dev mode: no credential check — accept anything.
            String u = (username == null || username.isBlank()) ? "dev" : username;
            Role role = store.find(u).map(AuthUser::role).orElse(Role.SUPERVISOR);
            String token = tokens.issue(u, List.of(role));
            return new LoginResponse(token, "Bearer", tokens.ttlSeconds(),
                    new LoginResponse.User(u, role));
        }
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new ProblemException(ProblemCode.UNAUTHENTICATED);
        }
        AuthUser user = store.find(username)
                .orElseThrow(() -> new ProblemException(ProblemCode.UNAUTHENTICATED));
        if (!passwordEncoder.matches(password, user.passwordHash())) {
            throw new ProblemException(ProblemCode.UNAUTHENTICATED);
        }
        String token = tokens.issue(username, List.of(user.role()));
        return new LoginResponse(token, "Bearer", tokens.ttlSeconds(),
                new LoginResponse.User(username, user.role()));
    }

    /** Exposed for controllers/tests that need the role of a known user. */
    public Role roleOf(String username) {
        return store.find(username).map(AuthUser::role)
                .orElseThrow(() -> new ProblemException(ProblemCode.UNAUTHENTICATED));
    }
}
