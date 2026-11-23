package geofence.store.jdbc;

import geofence.domain.Role;
import geofence.security.AuthUser;
import geofence.security.UserStore;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL-backed {@link UserStore}, active under the {@code persistence}
 * profile. Users are loaded at start-up by {@code UsersFileLoader} from the
 * deploy-time {@code USERS_FILE} secret and upserted here
 * ({@code INSERT ... ON CONFLICT (username) DO UPDATE}) so the registry is
 * durable and shared across instances. Cleartext is never stored: the loader
 * bcrypt-hashes plaintext before calling {@link #put}.
 *
 * <p>{@link DependsOnDatabaseInitialization} guarantees the Flyway migrations
 * (including the V2 {@code users} table) have run before this bean — and thus
 * before {@code UsersFileLoader}'s start-up upsert — initializes.
 */
@Repository
@Profile("persistence")
@DependsOnDatabaseInitialization
public class JdbcUserStore implements UserStore {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcUserStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void put(AuthUser user) {
        MapSqlParameterSource p = new MapSqlParameterSource()
                .addValue("username", user.username())
                .addValue("role", user.role().name())
                .addValue("passwordHash", user.passwordHash());
        jdbc.update(
                "INSERT INTO users (username, role, password_hash) "
                        + "VALUES (:username, :role, :passwordHash) "
                        + "ON CONFLICT (username) DO UPDATE "
                        + "SET role = EXCLUDED.role, password_hash = EXCLUDED.password_hash",
                p);
    }

    @Override
    public Optional<AuthUser> find(String username) {
        List<AuthUser> rows = jdbc.query(
                "SELECT username, role, password_hash FROM users WHERE username = :username",
                new MapSqlParameterSource("username", username),
                (rs, row) -> new AuthUser(
                        rs.getString("username"),
                        Role.valueOf(rs.getString("role")),
                        rs.getString("password_hash")));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public int size() {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM users",
                new MapSqlParameterSource(), Long.class);
        return count == null ? 0 : count.intValue();
    }
}
