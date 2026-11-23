package geofence;

import com.fasterxml.jackson.databind.ObjectMapper;
import geofence.domain.Role;
import geofence.security.AuthUser;
import geofence.security.InMemoryUserStore;
import geofence.security.UsersFileLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Focused tests for {@link UsersFileLoader} that treat the users file as a
 * deploy-time secret: it is read from whatever {@code USERS_FILE}
 * ({@code geofence.users-file}) points at — a classpath fixture, or a filesystem
 * path simulating a read-only mounted secret — and plaintext passwords are
 * bcrypt-hashed on load. A configured-but-missing file must fail start-up fast
 * rather than silently booting with no users.
 *
 * <p>Uses {@link ApplicationContextRunner} so no servlet container or Docker is
 * needed.
 */
class UsersFileLoaderTests {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class)
            .withBean(UsersFileLoader.class);

    @Configuration
    static class TestConfig {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        InMemoryUserStore userStore() {
            return new InMemoryUserStore();
        }

        @Bean
        PasswordEncoder passwordEncoder() {
            return new BCryptPasswordEncoder();
        }
    }

    @Test
    void loadsBundledDevUsersFromClasspath() {
        runner.withPropertyValues("geofence.users-file=classpath:dev-users.json")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    InMemoryUserStore store = ctx.getBean(InMemoryUserStore.class);
                    assertThat(store.size()).isEqualTo(22);
                    assertThat(store.find("feed")).map(AuthUser::role).hasValue(Role.INGEST);
                    assertThat(store.find("sup01")).map(AuthUser::role).hasValue(Role.SUPERVISOR);
                });
    }

    @Test
    void loadsMountedSecretFromFileSystemWithPlaintextBcrypt(@TempDir Path tmp) throws Exception {
        // Simulate a read-only mounted secret (docker secret / bind mount).
        Path secret = tmp.resolve("users.json");
        Files.writeString(secret, """
                [
                  {"username": "feed", "role": "INGEST", "password": "plain-secret"},
                  {"username": "op01", "role": "OPERATOR", "password": "another-secret"}
                ]""");

        runner.withPropertyValues("geofence.users-file=" + secret.toAbsolutePath())
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    InMemoryUserStore store = ctx.getBean(InMemoryUserStore.class);
                    assertThat(store.size()).isEqualTo(2);

                    AuthUser feed = store.find("feed").orElseThrow();
                    assertThat(feed.role()).isEqualTo(Role.INGEST);
                    // Cleartext is never retained — only the bcrypt hash.
                    assertThat(feed.passwordHash()).startsWith("$2");
                    PasswordEncoder enc = ctx.getBean(PasswordEncoder.class);
                    assertThat(enc.matches("plain-secret", feed.passwordHash())).isTrue();
                    assertThat(enc.matches("wrong", feed.passwordHash())).isFalse();

                    assertThat(store.find("op01")).map(AuthUser::role).hasValue(Role.OPERATOR);
                });
    }

    @Test
    void honoursFileUrlPrefixForMountedSecret(@TempDir Path tmp) throws Exception {
        Path secret = tmp.resolve("users.json");
        Files.writeString(secret,
                "[{\"username\":\"feed\",\"role\":\"INGEST\",\"password\":\"p\"}]");

        runner.withPropertyValues("geofence.users-file=file:" + secret.toAbsolutePath())
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx.getBean(InMemoryUserStore.class).find("feed")).isPresent();
                });
    }

    @Test
    void keepsPreBcryptedPasswordsAsIs(@TempDir Path tmp) throws Exception {
        // A password already starting with "$2" is treated as a bcrypt hash and not re-hashed.
        String hash = new BCryptPasswordEncoder().encode("keep-me");
        Path secret = tmp.resolve("users.json");
        Files.writeString(secret,
                "[{\"username\":\"feed\",\"role\":\"INGEST\",\"password\":\"" + hash + "\"}]");

        runner.withPropertyValues("geofence.users-file=" + secret.toAbsolutePath())
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    AuthUser feed = ctx.getBean(InMemoryUserStore.class).find("feed").orElseThrow();
                    assertThat(feed.passwordHash()).isEqualTo(hash);
                });
    }

    @Test
    void failsFastWhenConfiguredUsersFileMissing(@TempDir Path tmp) {
        Path missing = tmp.resolve("nope.json");
        runner.withPropertyValues("geofence.users-file=" + missing.toAbsolutePath())
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    // The IllegalStateException is wrapped by BeanCreationException;
                    // assert on the root cause so the message is meaningful.
                    Throwable t = ctx.getStartupFailure();
                    while (t.getCause() != null) {
                        t = t.getCause();
                    }
                    assertThat(t.getMessage()).contains("USERS_FILE");
                });
    }
}
