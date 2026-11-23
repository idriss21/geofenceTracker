package geofence.service;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ingest counter contract feeding {@code GET /api/v1/stats} and the ingest
 * logs. The counts are kept <em>in memory only</em> (per instance, via
 * atomics) — they are no longer persisted to the database. Each batch logs its
 * counts (see {@code IngestService}) so they can be scraped/aggregated by a
 * metrics backend (OpenTelemetry, later); until then the {@code /api/v1/stats}
 * figures reflect only the instance that served the request and reset on
 * restart.
 */
public interface IngestCounter {

    void reset();

    void recordReceived(int n);

    void recordAccepted(int n);

    void recordDuplicates(int n);

    void recordRejected(int n);

    long received();

    long accepted();

    long duplicates();

    long rejected();

    /**
     * Simple in-memory atomics. The single implementation, active under every
     * profile: counts are local to the JVM and reset on restart.
     */
    @Component
    class InMemoryIngestCounter implements IngestCounter {

        private final AtomicInteger received = new AtomicInteger();
        private final AtomicInteger accepted = new AtomicInteger();
        private final AtomicInteger duplicates = new AtomicInteger();
        private final AtomicInteger rejected = new AtomicInteger();

        @Override
        public void reset() {
            received.set(0);
            accepted.set(0);
            duplicates.set(0);
            rejected.set(0);
        }

        @Override
        public void recordReceived(int n) {
            received.addAndGet(n);
        }

        @Override
        public void recordAccepted(int n) {
            accepted.addAndGet(n);
        }

        @Override
        public void recordDuplicates(int n) {
            duplicates.addAndGet(n);
        }

        @Override
        public void recordRejected(int n) {
            rejected.addAndGet(n);
        }

        @Override
        public long received() {
            return received.get();
        }

        @Override
        public long accepted() {
            return accepted.get();
        }

        @Override
        public long duplicates() {
            return duplicates.get();
        }

        @Override
        public long rejected() {
            return rejected.get();
        }
    }
}
