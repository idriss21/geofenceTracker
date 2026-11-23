package geofence.api;

import geofence.domain.LoginRequest;
import geofence.domain.LoginResponse;
import geofence.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/v1/auth/login} — public. Returns a bearer JWT and the
 * authenticated user's role.
 */
@Tag(name = "Auth", description = "Authentication (public login)")
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @Operation(summary = "Login and obtain a bearer JWT", security = {})
    @PostMapping("/login")
    public LoginResponse login(@RequestBody(required = false) LoginRequest body) {
        return authService.login(body == null ? null : body.username(),
                body == null ? null : body.password());
    }
}
