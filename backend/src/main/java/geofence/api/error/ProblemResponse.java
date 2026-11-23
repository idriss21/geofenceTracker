package geofence.api.error;

/** RFC 9457 problem body: {@code {type,title,status,code,detail?,instance?}}. */
public record ProblemResponse(
        String type,
        String title,
        int status,
        String code,
        String detail,
        String instance) {
}
