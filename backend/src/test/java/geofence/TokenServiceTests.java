package geofence;

import geofence.domain.Role;
import geofence.security.Secrets;
import geofence.security.TokenService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenServiceTests {

    private TokenService service() {
        Secrets secrets = new Secrets();
        // test fallback key is used because JWT_SECRET_FILE is unset
        reflectInit(secrets);
        return new TokenService(secrets, 60);
    }

    @Test
    void issueAndVerifyRoundTrip() {
        TokenService ts = service();
        String token = ts.issue("op01", List.of(Role.OPERATOR));
        assertThat(ts.verify(token).getSubject()).isEqualTo("op01");
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        Secrets secrets = new Secrets();
        reflectInit(secrets);
        TokenService ts = new TokenService(secrets, -10); // already expired
        String token = ts.issue("op01", List.of(Role.OPERATOR));
        assertThatThrownBy(() -> ts.verify(token))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tamperedTokenIsRejected() {
        TokenService ts = service();
        String token = ts.issue("op01", List.of(Role.OPERATOR));
        String tampered = token.substring(0, token.length() - 4) + "AAAA";
        assertThatThrownBy(() -> ts.verify(tampered))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void reflectInit(Secrets secrets) {
        try {
            var m = Secrets.class.getDeclaredMethod("init");
            m.setAccessible(true);
            m.invoke(secrets);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
