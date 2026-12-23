package forge.chat.auth;

import java.time.Instant;
import java.util.UUID;

/** Who is calling, as proved by a verified token. */
public record Caller(UUID id, boolean admin, boolean bot, String token, Instant expires) {}