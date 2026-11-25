package geofence.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * springdoc-openapi configuration.
 *
 * <p>Registers the bearer JWT security scheme so every protected operation can
 * be tried from Swagger UI ("Authorize" → paste the token returned by
 * {@code POST /api/v1/auth/login}). The protected endpoints carry
 * {@code @SecurityRequirement(name = "bearer-jwt")}; public endpoints (login,
 * health) omit it.
 */
@Configuration
public class OpenApiConfig {

    public static final String BEARER_SCHEME = "bearer-jwt";

    @Bean
    public OpenAPI geofenceOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Geofence Alerting System API")
                        .description("Role-based access control (INGEST, OPERATOR, SUPERVISOR) over HMAC JWT.")
                        .version("1.0.0"))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME))
                .components(new Components()
                        .addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("Paste the accessToken returned by POST /api/v1/auth/login")));
    }
}
