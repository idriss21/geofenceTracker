package geofence.domain;

import java.util.List;

/** {@code POST /api/v1/reports/batch} 200 body. */
public record BatchResult(
        int received,
        int accepted,
        int duplicates,
        int rejected,
        List<Rejection> rejections) {

    public record Rejection(int line, String code, String detail) {
    }
}
