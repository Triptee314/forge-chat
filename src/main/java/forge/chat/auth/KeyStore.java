package forge.chat.auth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.chat.identity.IdentityClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Identity's public keys. Kept in memory and in a file, so tokens can be checked even when Identity is down. */
@Component
public class KeyStore {
    private static final Logger log = LoggerFactory.getLogger(KeyStore.class);
    private final IdentityClient identity;
    private final ObjectMapper mapper;
    private final Path file;
    private volatile Map<String, RSAPublicKey> keys = Map.of();
    private long lastFetch;

    public KeyStore(IdentityClient identity, ObjectMapper mapper, @Value("${forge.key-cache}") String path) {
        this.identity = identity;
        this.mapper = mapper;
        this.file = Path.of(path);
        try {
            Map<String, String> saved = mapper.readValue(Files.readString(file), new TypeReference<Map<String, String>>() {});
            this.keys = parse(saved);
        } catch (Exception ignored) {
            // no saved keys yet: they are fetched on first use
        }
    }

    public RSAPublicKey get(String kid) {
        RSAPublicKey key = keys.get(kid);
        if (key == null && refresh()) key = keys.get(kid);   // unknown key id: maybe Identity rotated its keys
        return key;
    }

    /** Ask Identity for its keys. At most once every 5 seconds. */
    public synchronized boolean refresh() {
        long now = System.currentTimeMillis();
        if (now - lastFetch < 5000) return false;
        lastFetch = now;
        try {
            Map<String, String> pems = new HashMap<>();
            for (var k : identity.signingKeys()) pems.put(k.getKid(), k.getPublicKeyPem());
            this.keys = parse(pems);
            try {
                Files.writeString(file, mapper.writeValueAsString(pems));
            } catch (IOException e) {
                log.warn("could not save the key cache: {}", e.toString());
            }
            return true;
        } catch (Exception e) {
            log.warn("could not fetch signing keys: {}", e.toString());
            return false;
        }
    }

    private static Map<String, RSAPublicKey> parse(Map<String, String> pems) throws Exception {
        Map<String, RSAPublicKey> out = new HashMap<>();
        for (var e : pems.entrySet()) {
            String body = e.getValue().replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(body);
            out.put(e.getKey(), (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der)));
        }
        return out;
    }
}