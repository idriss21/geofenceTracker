package geofence.domain;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

/**
 * Parses and validates one NDJSON report line (R6: bad input is isolated). A
 * line is either turned into a {@link Report} or rejected with one of the fixed
 * rejection codes:
 * <ul>
 *   <li>{@code MALFORMED_JSON} — not valid JSON / not a JSON object</li>
 *   <li>{@code MISSING_FIELD} — a required field is absent, null or empty</li>
 *   <li>{@code INVALID_COORDINATE} — lat/lon is not a JSON number or is out of range</li>
 *   <li>{@code INVALID_TIMESTAMP} — observedAt is not a parseable ISO-8601 instant</li>
 *   <li>{@code INVALID_FIELD} — anything else (assetId pattern, reportId length,
 *       heading range, wrong scalar type for an optional field)</li>
 * </ul>
 *
 * <p>Stateless and thread-safe (the supplied {@link ObjectMapper} must be
 * thread-safe, which Spring's is).
 */
public final class ReportParser {

    /** {@code ^[A-Z0-9][A-Z0-9-]{2,31}$} from the contract. */
    public static final Pattern ASSET_ID_PATTERN = Pattern.compile("^[A-Z0-9][A-Z0-9-]{2,31}$");

    private ReportParser() {
    }

    /** Outcome of parsing a single line: either a valid report or a rejection. */
    public record Outcome(Report report, String code, String detail) {
        public boolean rejected() {
            return code != null;
        }

        public static Outcome ok(Report r) {
            return new Outcome(r, null, null);
        }

        public static Outcome reject(String code, String detail) {
            return new Outcome(null, code, detail);
        }
    }

    public static Outcome parse(String line, ObjectMapper mapper) {
        try (JsonParser p = mapper.createParser(line)) {
            if (p.nextToken() != JsonToken.START_OBJECT) {
                return Outcome.reject("MALFORMED_JSON", null);
            }

            ParsedFields f = readFields(p);

            return validateAndBuild(f);

        } catch (IOException e) {
            return Outcome.reject("MALFORMED_JSON", null);
        }
    }

    private static ParsedFields readFields(JsonParser p) throws IOException {
        ParsedFields f = new ParsedFields();

        while (p.nextToken() != JsonToken.END_OBJECT) {
            String name = p.currentName();
            p.nextToken();

            switch (name) {
                case "reportId" -> f.reportId = readText(p);
                case "assetId" -> f.assetId = readText(p);
                case "observedAt" -> f.observedAt = readText(p);
                case "lat" -> f.lat = readDouble(p);
                case "lon" -> f.lon = readDouble(p);
                case "kind" -> f.kind = readText(p);
                case "source" -> f.source = readText(p);
                case "speedKn" -> f.speedKn = readDouble(p);
                case "headingDeg" -> f.headingDeg = readDouble(p);
                default -> p.skipChildren();
            }
        }

        return f;
    }

    private static Outcome validateAndBuild(ParsedFields f) {

        if (f.reportId == null || f.reportId.isBlank())
            return Outcome.reject("MISSING_FIELD", "reportId");

        if (f.reportId.length() > 64)
            return Outcome.reject("INVALID_FIELD", "reportId");

        if (f.assetId == null || f.assetId.isBlank())
            return Outcome.reject("MISSING_FIELD", "assetId");

        if (!ASSET_ID_PATTERN.matcher(f.assetId).matches())
            return Outcome.reject("INVALID_FIELD", "assetId");

        if (f.observedAt == null || f.observedAt.isBlank())
            return Outcome.reject("MISSING_FIELD", "observedAt");

        final Instant observedAt;
        try {
            observedAt = Instant.parse(f.observedAt);
        } catch (DateTimeParseException e) {
            return Outcome.reject("INVALID_TIMESTAMP", "observedAt");
        }

        if (f.lat == null || f.lon == null)
            return Outcome.reject("MISSING_FIELD", "coordinates");

        if (!Double.isFinite(f.lat) || !Double.isFinite(f.lon)
                || f.lat < -90 || f.lat > 90
                || f.lon < -180 || f.lon > 180)
            return Outcome.reject("INVALID_COORDINATE", "coordinates");

        if (f.headingDeg != null &&
                (!Double.isFinite(f.headingDeg)
                        || f.headingDeg < 0 || f.headingDeg > 360))
            return Outcome.reject("INVALID_FIELD", "headingDeg");

        return Outcome.ok(new Report(
                f.reportId,
                f.assetId,
                observedAt,
                f.lat,
                f.lon,
                f.kind,
                f.speedKn,
                f.headingDeg,
                f.source
        ));
    }

    private static String readText(JsonParser p) throws IOException {
        return p.currentToken() == JsonToken.VALUE_STRING
                ? p.getText()
                : null;
    }

    private static Double readDouble(JsonParser p) throws IOException {
        return p.currentToken() != null && p.currentToken().isNumeric()
                ? p.getDoubleValue()
                : null;
    }

    private static final class ParsedFields {
        String reportId, assetId, observedAt, kind, source;
        Double lat, lon, speedKn, headingDeg;
    }

    private static boolean isMissing(JsonNode node) {
        return node == null || node.isNull();
    }
}
