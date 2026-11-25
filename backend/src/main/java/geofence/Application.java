package geofence;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.sql.init.SqlInitializationAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Geofence alerting system backend.
 *
 * <p>Entry point. Security (RBAC) is configured in {@code geofence.config.SecurityConfig}.
 *
 * <p>Database autoconfiguration is excluded here so the default profile runs
 * with no PostgreSQL dependency (in-memory stores). Activating the
 * {@code persistence} profile re-imports these autoconfigurations through
 * {@code geofence.config.PersistenceConfig} and swaps in the JDBC-backed
 * stores, making the schema (Flyway V1) the authority for R1/R2/R3.
 */
@EnableScheduling
@SpringBootApplication(exclude = {
        DataSourceAutoConfiguration.class,
        DataSourceTransactionManagerAutoConfiguration.class,
        SqlInitializationAutoConfiguration.class,
        FlywayAutoConfiguration.class
})
public class Application {

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
