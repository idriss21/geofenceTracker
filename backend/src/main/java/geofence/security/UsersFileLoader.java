package geofence.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import geofence.domain.Role;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Reads the users file at start-up, bcrypt-hashes any plaintext passwords, and
 * upserts users into the configured {@link UserStore}. This is the only place passwords
 * are touched; nothing else ever sees cleartext.
 *
 * <p>The file is a <strong>deploy-time secret</strong> shaped like
 * {@code candidate-pack/seed-users.sample.json} ({@code [{username, role, password}]})
 * — never bake real credentials into an image or the repository. At deploy time the
 * operator places a real {@code users.json} (a different file than dev) and points
 * the backend at it with {@code USERS_FILE}:
 * <ul>
 *   <li>a filesystem path to a read-only mounted secret, e.g.
 *       {@code USERS_FILE=/run/secrets/users.json} (the docker-secrets / bind-mount
 *       form),</li>
 *   <li>a {@code file:} URL, e.g. {@code USERS_FILE=file:/etc/geofence/users.json}, or</li>
 *   <li>a {@code classpath:} resource (test/dev only).</li>
 * </ul>
 *
 * <p>If {@code USERS_FILE} is not set, a bundled {@code classpath:dev-users.json}
 * fixture is used so the runnable skeleton boots locally. When that fallback is
 * used while RBAC is enabled a loud warning is logged — in production always mount
 * a real secret and set {@code USERS_FILE}. If a {@code USERS_FILE} <em>is</em>
 * configured but the file is missing or unreadable, start-up fails fast rather than
 * silently running with no users.
 */
@Component
public class UsersFileLoader {

    private static final Logger log = LoggerFactory.getLogger(UsersFileLoader.class);

    /**
     * Bundled dev/test fixture used when no {@code USERS_FILE} is configured.
     */
    static final String DEV_FIXTURE = "classpath:dev-users.json";

    private final ObjectMapper mapper;
    private final UserStore store;
    private final PasswordEncoder passwordEncoder;
    private final ResourceLoader resourceLoader;

    @Value("${geofence.users-file:" + DEV_FIXTURE + "}")
    private String usersFile;

    @Value("${geofence.security.enabled:true}")
    private boolean securityEnabled;

    public UsersFileLoader(ObjectMapper mapper, UserStore store,
                           PasswordEncoder passwordEncoder, ResourceLoader resourceLoader) {
        this.mapper = mapper;
        this.store = store;
        this.passwordEncoder = passwordEncoder;
        this.resourceLoader = resourceLoader;
    }

    @PostConstruct
    void load() {
        Resource resource = resolve(usersFile);
        if (resource == null || !resource.exists()) {
            throw new IllegalStateException(
                    "geofence.users-file (USERS_FILE) does not exist or is not readable: "
                            + (usersFile != null && !usersFile.isBlank() ? usersFile : "<unset>"));
        }
        JsonNode root;
        try (InputStream in = resource.getInputStream()) {
            root = mapper.readTree(in);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to read/parse users file: " + resource.getDescription(), e);
        }
        if (!root.isArray()) {
            throw new IllegalStateException(
                    "Users file must be a JSON array of {username, role, password}: "
                            + resource.getDescription());
        }
        int count = 0;
        for (JsonNode node : root) {
            String username = node.get("username").asText();
            Role role = Role.fromString(node.get("role").asText());
            String raw = node.get("password").asText();
            // Already-hashed (bcrypt) passwords start with $2; otherwise hash now.
            String hash = raw.startsWith("$2") ? raw : passwordEncoder.encode(raw);
            store.put(new AuthUser(username, role, hash));
            count++;
        }
        if (count == 0) {
            throw new IllegalStateException(
                    "Users file contained no users: " + resource.getDescription());
        }
        boolean usingDevFixture = DEV_FIXTURE.equals(usersFile);
        if (usingDevFixture && securityEnabled) {
            log.warn("USERS_FILE not set; using bundled dev-users.json with RBAC enabled. "
                    + "This is NOT safe for production — mount a real users secret read-only "
                    + "and set USERS_FILE to its path.");
        }
        log.info("Loaded {} user(s) from {}", count,
                usingDevFixture ? DEV_FIXTURE : resource.getDescription());
    }

    /**
     * Resolve the configured location to a {@link Resource}. A bare filesystem path
     * (e.g. {@code /run/secrets/users.json}) is detected via {@link Files#exists} so
     * mounted secrets work without a {@code file:} prefix; otherwise
     * {@code classpath:} / {@code file:} prefixes are honoured, and a bare name falls
     * back to the classpath.
     */
    private Resource resolve(String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        if (location.startsWith("classpath:") || location.startsWith("file:")) {
            return resourceLoader.getResource(location);
        }
        Path path = Path.of(location);
        if (Files.exists(path)) {
            return new FileSystemResource(path);
        }
        // Bare name (e.g. "dev-users.json") → classpath.
        return new ClassPathResource(location);
    }
}
