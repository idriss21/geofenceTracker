package geofence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import geofence.api.error.ProblemCode;
import geofence.api.error.ProblemException;
import geofence.domain.Alert;
import geofence.domain.AssetPosition;
import geofence.domain.BatchResult;
import geofence.domain.Report;
import geofence.domain.ReportParser;
import geofence.domain.SourceType;
import geofence.domain.TrackPoint;
import geofence.store.AlertStore;
import geofence.store.AssetStore;
import geofence.store.ZoneIndex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The batch ingest pipeline implementing the ingest-side business rules:
 *
 * <ul>
 *   <li><b>R1 (exactly-once effect).</b> A repeated {@code reportId} changes
 *       nothing — no second track point, no current-position move, no alert. It
 *       is counted as a duplicate.</li>
 *   <li><b>R2 (event-time order).</b> The current position of an asset is its
 *       accepted report with the newest {@code observedAt}. A report older than
 *       (or equal to) the current position goes into the track only: it never
 *       moves the current position and never raises an alert.</li>
 *   <li><b>R3 + alert rule.</b> When an asset's current position transitions
 *       from outside a RESTRICTED zone (or from no position) to inside it, an
 *       OPEN alert is opened — unless an OPEN/CLAIMED alert already exists for
 *       that (asset, zone). ADVISORY zones never alert. Staying inside raises
 *       nothing; after an alert is RESOLVED the next entry raises a new one.</li>
 *   <li><b>R6 (bad input is isolated).</b> Each line is parsed and validated
 *       independently via {@link ReportParser}; a bad line is counted as
 *       rejected and never blocks the good lines around it.</li>
 * </ul>
 *
 * <p>The pipeline runs in three phases:
 * <ol>
 *   <li><b>Count + collect</b> the non-empty lines, tagging each with its
 *       1-based line number (used for R6 rejections).</li>
 *   <li><b>Parse/validate</b> each line in isolation (R6).</li>
 *   <li><b>Apply</b> the accepted reports in a single sequential pass against
 *       batched store calls: one multi-row {@code markSeenBatch} (R1), one
 *       {@code currentBatch} read + one {@code setCurrentBatch} upsert (R2),
 *       and one {@code openBatch} (R3). Collapsing the per-report DB
 *       round-trips into a handful of statements is where the speed-up comes
 *       from.</li>
 * </ol>
 *
 * <p>The answer is always {@code 200} with a {@link BatchResult}. Size and
 * line-count limits raise {@code 413 PAYLOAD_TOO_LARGE}; the media-type gate
 * ({@code 415}) is enforced on the controller.
 */
@Service
public class IngestService {

    private static final int MAX_LINES = 1000;
    private static final int MAX_BYTES = 5 * 1024 * 1024;

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    private final AssetStore assets;
    private final AlertStore alerts;
    private final ZoneIndex zoneIndex;
    private final IngestCounter counters;
    private final ObjectMapper mapper;
    private final geofence.events.AlertEventPublisher events;

    public IngestService(AssetStore assets, AlertStore alerts, ZoneIndex zoneIndex,
                         IngestCounter counters, ObjectMapper mapper,
                         geofence.events.AlertEventPublisher events) {
        this.assets = assets;
        this.alerts = alerts;
        this.zoneIndex = zoneIndex;
        this.counters = counters;
        this.mapper = mapper;
        this.events = events;
    }

    public BatchResult ingest(String body) {
        if (body == null || body.isEmpty()) {
            return new BatchResult(0, 0, 0, 0, List.of());
        }
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new ProblemException(ProblemCode.PAYLOAD_TOO_LARGE);
        }
        String[] rawLines = body.split("\n", -1);

        // Phase 1: collect non-empty lines with their 1-based line number.
        List<IndexedLine> lines = new ArrayList<>();
        for (String raw : rawLines) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            lines.add(new IndexedLine(lines.size() + 1, line));
        }
        if (lines.size() > MAX_LINES) {
            throw new ProblemException(ProblemCode.PAYLOAD_TOO_LARGE, "too many non-empty lines");
        }

        // Phase 2: parse + validate each line (R6).
        List<Parsed> parsed = parseLines(lines);

        // Split parse outcomes into ordered rejections and candidate reports.
        List<BatchResult.Rejection> rejections = new ArrayList<>();
        List<Report> reports = new ArrayList<>();
        for (Parsed p : parsed) {
            if (p.rejected()) {
                rejections.add(new BatchResult.Rejection(p.lineNo(), p.code(), p.detail()));
            } else {
                reports.add(p.report());
            }
        }

        // Phase 3 (sequential, batched store calls): R1 -> R2 -> R3.
        // R1: batched exactly-once gate.
        boolean[] seen = assets.markSeenBatch(reports);
        List<Report> acceptedReports = new ArrayList<>();
        int duplicates = 0;
        for (int i = 0; i < reports.size(); i++) {
            if (seen[i]) {
                acceptedReports.add(reports.get(i));
            } else {
                duplicates++;
            }
        }

        // Group accepted reports per asset, preserving arrival order (R2/R3 need
        // per-asset order; the result only needs counts).
        Map<String, List<Report>> byAsset = new LinkedHashMap<>();
        for (Report r : acceptedReports) {
            byAsset.computeIfAbsent(r.assetId(), k -> new ArrayList<>()).add(r);
        }

        // One batched read of every touched asset's current position.
            Map<String, AssetPosition> currentBefore = assets.currentBatch(byAsset.keySet());

        List<AssetPosition> setCurrents = new ArrayList<>();
        List<AlertStore.OpenRequest> pendingOpens = new ArrayList<>();
        Instant now = Instant.now();

        for (Map.Entry<String, List<Report>> e : byAsset.entrySet()) {
            String assetId = e.getKey();
            AssetPosition running = currentBefore.get(assetId); // may be null
            AssetPosition lastNew = null;
            for (Report report : e.getValue()) {
                // Every accepted report appends a track point (late ones too).
                assets.addTrack(assetId, new TrackPoint(
                        report.reportId(), report.observedAt(),
                        report.lat(), report.lon(), report.source(),
                        SourceType.derive(report.source())));

                // R2: current position = newest observedAt.
                AssetPosition previous = running;
                boolean becomesCurrent = previous == null
                        || report.observedAt().isAfter(previous.observedAt());
                if (becomesCurrent) {
                    AssetPosition newPos = new AssetPosition(
                            assetId, report.reportId(), report.observedAt(),
                            report.lat(), report.lon(), report.kind(),
                            report.speedKn(), report.headingDeg(), report.source(),
                            SourceType.derive(report.source()));
                    running = newPos;
                    lastNew = newPos;

                    // R3 + alert rule: outside -> inside a RESTRICTED zone opens an alert.
                    for (String zoneId : zoneIndex.restrictedContaining(report.lat(), report.lon())) {
                        boolean wasInside = previous != null
                                && zoneIndex.contains(zoneId, previous.lat(), previous.lon());
                        if (!wasInside) {
                            pendingOpens.add(new AlertStore.OpenRequest(
                                    assetId, zoneId, report.reportId(),
                                    report.observedAt(), now));
                        }
                    }
                }
            }
            if (lastNew != null) {
                setCurrents.add(lastNew);
            }
        }

        // R2 write + R3 open, each in one statement. R3 relies on the partial
        // unique index (ON CONFLICT) to suppress a duplicate open when an active
        // alert already exists, so re-entry while active opens nothing new.
        assets.setCurrentBatch(setCurrents);
        List<Alert> opened = alerts.openBatch(pendingOpens);
        for (Alert a : opened) {
            events.publish(a);
        }

        int accepted = acceptedReports.size();
        counters.recordReceived(lines.size());
        counters.recordAccepted(accepted);
        counters.recordDuplicates(duplicates);
        counters.recordRejected(rejections.size());

        log.info("ingest batch received={} accepted={} duplicates={} rejected={}",
                lines.size(), accepted, duplicates, rejections.size());

        return new BatchResult(lines.size(), accepted, duplicates, rejections.size(), rejections);
    }

    private List<Parsed> parseLines(List<IndexedLine> lines) {
        List<Parsed> out = new ArrayList<>(lines.size());
        for (IndexedLine il : lines) {
            out.add(parseOne(il));
        }
        return out;
    }

    private Parsed parseOne(IndexedLine il) {
        ReportParser.Outcome outcome = ReportParser.parse(il.text(), mapper);
        if (outcome.rejected()) {
            return Parsed.rejected(il.lineNo(), outcome.code(), outcome.detail());
        }
        return Parsed.ok(il.lineNo(), outcome.report());
    }

    /** A non-empty input line with its 1-based position in the batch. */
    private record IndexedLine(int lineNo, String text) {
    }

    /** One line's parse outcome: a report, or a rejection code + detail. */
    private record Parsed(int lineNo, Report report, String code, String detail) {
        boolean rejected() {
            return code != null;
        }

        static Parsed ok(int lineNo, Report report) {
            return new Parsed(lineNo, report, null, null);
        }

        static Parsed rejected(int lineNo, String code, String detail) {
            return new Parsed(lineNo, null, code, detail);
        }
    }
}
