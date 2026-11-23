package geofence.config;

import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import javax.sql.DataSource;

/**
 * Activated only under the {@code persistence} profile. It re-imports the
 * database / Flyway autoconfigurations that {@code Application} excludes by
 * default (so the in-memory skeleton needs no PostgreSQL), and exposes a
 * {@link NamedParameterJdbcTemplate} for the JDBC-backed stores in
 * {@code geofence.store.jdbc}.
 *
 * <p>With this profile active:
 * <ul>
 *   <li>{@code application-persistence.yml} supplies the datasource
 *       ({@code DB_URL} / {@code DB_USER} / {@code DB_PASSWORD}),</li>
 *   <li>Flyway runs {@code db/migration/V1__baseline.sql} at start-up
 *       (forward-only),</li>
 *   <li>the JDBC stores replace the in-memory ones (see {@code @Profile} on each
 *       store implementation), enforcing R1/R2/R3 at the database level.</li>
 * </ul>
 */
@Configuration
@Profile("persistence")
@Import({
        DataSourceAutoConfiguration.class,
        DataSourceTransactionManagerAutoConfiguration.class,
        FlywayAutoConfiguration.class
})
public class PersistenceConfig {

    @Bean
    NamedParameterJdbcTemplate namedParameterJdbcTemplate(DataSource dataSource) {
        return new NamedParameterJdbcTemplate(dataSource);
    }
}
