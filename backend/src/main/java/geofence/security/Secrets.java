package geofence.security;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Loads the HMAC signing key from {@code JWT_SECRET_FILE}. If the env var is not
 * set (local/test only) a non-production fallback key is used so the app still
 * boots. Production deployments must always set {@code JWT_SECRET_FILE}.
 */
@Component
public class Secrets {

    private static final Logger log = LoggerFactory.getLogger(Secrets.class);

    /** Minimum key length for HS256 (256 bits). */
    private static final int MIN_SECRET_BYTES = 32;

    private static final byte[] DEV_FALLBACK =
            "geofence-dev-secret-change-me-please-32-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    @Value("${geofence.jwt.secret-file:}")
    private String jwtSecretFile;

    private byte[] jwtSecret;

    @PostConstruct
    void init() {
        byte[] secret;
        if (jwtSecretFile != null && !jwtSecretFile.isBlank() && Files.exists(Path.of(jwtSecretFile))) {
            try {
                secret = Files.readAllBytes(Path.of(jwtSecretFile));
            } catch (Exception e) {
                throw new IllegalStateException("Failed to read JWT_SECRET_FILE: " + jwtSecretFile, e);
            }
            log.info("Loaded JWT signing key from {}", jwtSecretFile);
        } else {
            secret = DEV_FALLBACK;
            log.warn("JWT_SECRET_FILE not set; using development fallback key. Do NOT use in production.");
        }
        if (secret.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT secret must be at least " + MIN_SECRET_BYTES + " bytes for HS256");
        }
        this.jwtSecret = secret;
    }

    public byte[] jwtSecret() {
        return Arrays.copyOf(jwtSecret, jwtSecret.length);
    }
}
