package geofence.api.error;

import org.springframework.stereotype.Component;

/** Builds {@link ProblemResponse} instances with a stable {@code type} ("about:blank"). */
@Component
public class ProblemFactory {

    public ProblemResponse create(ProblemCode code, String detail, String instance) {
        return new ProblemResponse(
                "about:blank",
                code.title,
                code.status,
                code.name(),
                detail,
                instance);
    }
}
