package geofence.store;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * No-op {@link ZonesPersister} for the default (DB-free) profile: zones are
 * held only in the in-memory {@link ZoneStore} / {@link ZoneIndex}.
 */
@Component
@Profile("!persistence")
public class NoOpZonesPersister implements ZonesPersister {

    @Override
    public void persist(Map<String, Object> featureCollection) {
        // no-op — nothing to persist without a database
    }
}
