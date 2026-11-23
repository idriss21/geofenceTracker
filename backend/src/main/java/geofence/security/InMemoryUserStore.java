package geofence.security;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * In-memory user registry populated by {@link UsersFileLoader} at start-up.
 * Thread-safe. Active under the default (DB-free) profile; the
 * {@code persistence} profile swaps in the PostgreSQL-backed
 * {@code JdbcUserStore}. Held in memory for the runnable skeleton.
 */
@Component
@Profile("!persistence")
public class InMemoryUserStore implements UserStore {

    private final ConcurrentMap<String, AuthUser> users = new ConcurrentHashMap<>();

    public void put(AuthUser user) {
        users.put(user.username(), user);
    }

    public Optional<AuthUser> find(String username) {
        return Optional.ofNullable(users.get(username));
    }

    public int size() {
        return users.size();
    }
}
