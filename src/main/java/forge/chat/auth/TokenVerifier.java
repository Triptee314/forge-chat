package forge.chat.auth;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.DecodedJWT;
import java.security.interfaces.RSAPublicKey;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import java.util.List;
@Component
public class TokenVerifier {
    private final KeyStore keys;

    public TokenVerifier(KeyStore keys) {
        this.keys = keys;
    }

    /** Returns the caller if the token is genuine and unexpired. Returns null for anything else. */
    public Caller verify(String token) {
        try {
            RSAPublicKey key = keys.get(JWT.decode(token).getKeyId());
            if (key == null) return null;
            // RSA256 only: a token claiming any other algorithm is rejected. Expiry is checked too.
            DecodedJWT jwt = JWT.require(Algorithm.RSA256(key, null)).build().verify(token);
            if (jwt.getSubject() == null || jwt.getExpiresAt() == null) return null;
                       List<String> scopes = jwt.getClaim("scopes").asList(String.class);
            return new Caller(UUID.fromString(jwt.getSubject()),
                    Boolean.TRUE.equals(jwt.getClaim("is_admin").asBoolean()),
                    Boolean.TRUE.equals(jwt.getClaim("is_bot").asBoolean()),
                    token, jwt.getExpiresAt().toInstant(), scopes == null ? List.of() : scopes);
        } catch (Exception e) {
            return null;
        }
    }
}