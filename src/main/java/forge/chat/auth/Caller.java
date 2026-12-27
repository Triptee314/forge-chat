package forge.chat.auth;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Who is calling, as proved by a verified token. Agents carry scopes such as chat:post. */
public record Caller(UUID id, boolean admin, boolean bot, String token, Instant expires, List<String> scopes) {}