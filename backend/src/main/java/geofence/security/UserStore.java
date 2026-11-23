package geofence.security;

import java.util.Optional;

/**
 * User registry contract, populated at start-up by {@link UsersFileLoader} from
 * the deploy-time users secret ({@code USERS_FILE}).
 *
 * <p>Two implementations, selected by Spring profile:
 * <ul>
 *   <li>{@link InMemoryUserStore} (default, {@code !persistence}) — holds users
 *       in a concurrent map for the DB-free runnable skeleton.</li>
 *   <li>{@code geofence.store.jdbc.JdbcUserStore} ({@code persistence}) — upserts
 *       users into the PostgreSQL {@code users} table (V2) so the registry
 *       survives restarts and is shared across instances.</li>
 * </ul>
 */
public interface UserStore {

    /** Upsert a user (keyed by username). */
    void put(AuthUser user);

    /** Look up a user by username. */
    Optional<AuthUser> find(String username);

    /** Number of registered users. */
    int size();
}
