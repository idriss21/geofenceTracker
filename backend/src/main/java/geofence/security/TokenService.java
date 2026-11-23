package geofence.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import geofence.domain.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Date;
import java.util.List;

/**
 * Issues and verifies HS256 JWTs. Claims: {@code sub} = username,
 * {@code roles} = list of role names, {@code iat}/{@code exp}. The same HMAC
 * secret is used by the resource-server {@code JwtDecoder}, so a token issued by
 * either backend instance is accepted by the other.
 */
@Component
public class TokenService {

    private final byte[] secret;
    private final long ttlSeconds;

    public TokenService(Secrets secrets, @Value("${geofence.jwt.ttl-seconds:3600}") long ttlSeconds) {
        this.secret = secrets.jwtSecret();
        this.ttlSeconds = ttlSeconds;
    }

    public long ttlSeconds() {
        return ttlSeconds;
    }

    public String issue(String username, List<Role> roles) {
        try {
            Date now = Date.from(Instant.now());
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(username)
                    .claim("roles", roles.stream().map(Role::name).toList())
                    .issueTime(now)
                    .expirationTime(Date.from(Instant.now().plusSeconds(ttlSeconds)))
                    .build();
            JWSObject jws = new JWSObject(new JWSHeader(JWSAlgorithm.HS256), new Payload(claims.toJSONObject()));
            jws.sign(new MACSigner(secret));
            return jws.serialize();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to issue JWT", e);
        }
    }

    /** Verifies signature + expiration and returns the claims, or throws. */
    public JWTClaimsSet verify(String token) {
        try {
            JWSObject jws = JWSObject.parse(token);
            if (!jws.verify(new MACVerifier(secret))) {
                throw new IllegalArgumentException("invalid signature");
            }
            JWTClaimsSet claims = JWTClaimsSet.parse(jws.getPayload().toJSONObject());
            Date exp = claims.getExpirationTime();
            if (exp == null || exp.before(Date.from(Instant.now()))) {
                throw new IllegalArgumentException("expired token");
            }
            return claims;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid token", e);
        }
    }
}
