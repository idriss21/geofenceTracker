package geofence.security;

import geofence.api.error.ProblemCode;
import geofence.api.error.ProblemException;
import geofence.domain.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Reads the authenticated principal from the {@link Jwt} held in the security
 * context.
 *
 * <p>When {@code geofence.security.enabled=false} (dev only) and no JWT is
 * present, the helpers fall back to a dev principal ({@code dev} /
 * {@code SUPERVISOR}) so the ownership-aware endpoints keep working without a
 * token. With security enabled (default) there is no fallback and a missing
 * JWT yields {@code 401 UNAUTHENTICATED}.
 */
@Component
public class SecurityUtil {

    private final boolean devMode;

    public SecurityUtil(@Value("${geofence.security.enabled:true}") boolean securityEnabled) {
        this.devMode = !securityEnabled;
    }

    public String currentUsername() {
        Jwt jwt = jwtOrNull();
        if (jwt != null) {
            return jwt.getSubject();
        }
        if (devMode) {
            return "dev";
        }
        throw new ProblemException(ProblemCode.UNAUTHENTICATED);
    }

    public Role currentRole() {
        Jwt jwt = jwtOrNull();
        if (jwt != null) {
            Object rolesClaim = jwt.getClaim("roles");
            if (rolesClaim instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof String s) {
                return Role.fromString(s);
            }
            throw new ProblemException(ProblemCode.FORBIDDEN, "token has no roles");
        }
        if (devMode) {
            return Role.SUPERVISOR;
        }
        throw new ProblemException(ProblemCode.UNAUTHENTICATED);
    }

    private Jwt jwtOrNull() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof Jwt jwt)) {
            return null;
        }
        return jwt;
    }
}
