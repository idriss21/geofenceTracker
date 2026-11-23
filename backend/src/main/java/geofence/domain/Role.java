package geofence.domain;

/**
 * The three roles of the fixed contract.
 *
 * <p>Spring authorities are derived as {@code ROLE_<name>} (the standard
 * {@code GrantedAuthority} prefix) so that {@code hasRole("INGEST")} etc. work
 * naturally in the security configuration.
 */
public enum Role {
    INGEST,
    OPERATOR,
    SUPERVISOR;

    /** The {@code ROLE_}-prefixed authority used by Spring Security. */
    public String authority() {
        return "ROLE_" + name();
    }

    /** Parse case-insensitively; throws {@link IllegalArgumentException} on unknown values. */
    public static Role fromString(String value) {
        return Role.valueOf(value.trim().toUpperCase());
    }
}
