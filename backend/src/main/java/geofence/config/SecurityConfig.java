package geofence.config;


import geofence.api.error.ProblemAccessDeniedHandler;
import geofence.api.error.ProblemAuthenticationEntryPoint;
import geofence.security.AuthUser;
import geofence.security.Secrets;
import geofence.security.UserStore;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/**
 * Spring Security RBAC wiring: stateless filter chain, HMAC JWT resource server,
 * per-endpoint role rules, and problem+json error rendering.
 *
 * <pre>
 *   /health, /api/v1/auth/login        -> permitAll
 *   /api/v1/reports/batch              -> hasRole('INGEST')
 *   /api/v1/stats                      -> authenticated()        (any role)
 *   /api/v1/assets/**                  -> hasAnyRole(OPERATOR, SUPERVISOR)
 *   /api/v1/alerts/**                  -> hasAnyRole(OPERATOR, SUPERVISOR)
 *   /api/v1/zones                      -> hasAnyRole(OPERATOR, SUPERVISOR)
 *   any other /api/v1/**               -> authenticated()
 * </pre>
 *
 * <p>For local development the entire security layer can be disabled by setting
 * {@code geofence.security.enabled=false} (env {@code SECURITY_ENABLED=false}).
 * When disabled the filter chain permits every request (no JWT validation, no
 * role rules) and {@link geofence.security.SecurityUtil} falls back to a dev
 * principal ({@code dev} / {@code SUPERVISOR}) so the ownership-aware endpoints
 * still work without a token. <strong>Never enable this in production.</strong>
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    private final ProblemAuthenticationEntryPoint authenticationEntryPoint;
    private final ProblemAccessDeniedHandler accessDeniedHandler;

    @Value("${geofence.security.enabled:true}")
    private boolean securityEnabled;

    public SecurityConfig(ProblemAuthenticationEntryPoint authenticationEntryPoint,
                          ProblemAccessDeniedHandler accessDeniedHandler) {
        this.authenticationEntryPoint = authenticationEntryPoint;
        this.accessDeniedHandler = accessDeniedHandler;
    }

    @PostConstruct
    void warnIfDisabled() {
        if (!securityEnabled) {
            log.warn("geofence.security.enabled=false — Spring Security RBAC is DISABLED; "
                    + "all endpoints are public and SecurityUtil uses a dev principal. "
                    + "Do NOT use in production.");
        }
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public UserDetailsService userDetailsService(UserStore store) {
        return username -> store.find(username)
                .map(this::toSpringUser)
                .orElseThrow(() -> new org.springframework.security.core.userdetails.UsernameNotFoundException(username));
    }

    private org.springframework.security.core.userdetails.UserDetails toSpringUser(AuthUser u) {
        return org.springframework.security.core.userdetails.User.withUsername(u.username())
                .password(u.passwordHash())
                .authorities(new SimpleGrantedAuthority(u.role().authority()))
                .build();
    }

    @Bean
    public JwtDecoder jwtDecoder(Secrets secrets) {
        SecretKey key = new SecretKeySpec(secrets.jwtSecret(), "HmacSHA256");
        return NimbusJwtDecoder.withSecretKey(key).build();
    }

    /**
     * Maps the JWT {@code roles} claim to {@code ROLE_*} authorities. Replaces the
     * default {@code scope}/{@code scp} behaviour of the resource server.
     */
    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        converter.setPrincipalClaimName("sub");
        return converter;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           JwtAuthenticationConverter jwtAuthenticationConverter) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS));

        if (!securityEnabled) {
            // Dev mode: no JWT, no role rules — everything is public.
            http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
            return http.build();
        }

        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/health",
                                "/api/v1/auth/login",
                                // OpenAPI 3 spec + Swagger UI
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/swagger-ui.html").permitAll()
                        .requestMatchers("/api/v1/reports/batch").hasRole("INGEST")
                        .requestMatchers("/api/v1/assets/**").hasAnyRole("OPERATOR", "SUPERVISOR")
                        .requestMatchers("/api/v1/alerts/**").hasAnyRole("OPERATOR", "SUPERVISOR")
                        .requestMatchers("/api/v1/zones").hasAnyRole("OPERATOR", "SUPERVISOR")
                        .requestMatchers("/api/v1/stream/**").hasAnyRole("OPERATOR", "SUPERVISOR")
                        .requestMatchers("/api/v1/**").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(eh -> eh
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)));
        return http.build();
    }


}
