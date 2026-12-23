package forge.chat.events;

import com.fasterxml.jackson.databind.JsonNode;
import forge.chat.realtime.Realtime;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.chat.auth.KeyStore;
import forge.chat.members.MemberDirectory;
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.PullSubscribeOptions;
import io.nats.client.api.ConsumerConfiguration;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class EventConsumer {
    private static final Logger log = LoggerFactory.getLogger(EventConsumer.class);
    private static final Pattern PROJECT_KEY = Pattern.compile("^[A-Z]{2,10}$");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final MemberDirectory directory;
    private final KeyStore keys;
    private final ObjectMapper mapper;
    private final String natsUrl;
    private final Realtime realtime;
    public EventConsumer(JdbcTemplate jdbc, TransactionTemplate tx, MemberDirectory directory, KeyStore keys,
                         ObjectMapper mapper, @Value("${forge.nats-url}") String natsUrl,Realtime realtime) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.directory = directory;
        this.keys = keys;
        this.mapper = mapper;
        this.natsUrl = natsUrl;
        this.realtime = realtime;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        // Background threads, so the service starts (and answers requests) even when NATS or Identity are down.
        daemon("startup", () -> {
            keys.refresh();
            directory.backfill();
        });
        daemon("events-member", () -> listen("MEMBER", "member.>"));
        daemon("events-project", () -> listen("TRACKER", "project.>"));
    }

    private void daemon(String name, Runnable work) {
        Thread t = new Thread(work, name);
        t.setDaemon(true);
        t.start();
    }

    /** One durable consumer per stream. A restart continues where it stopped; downtime is caught up. */
    private void listen(String stream, String subject) {
        while (true) {
            try (Connection nc = Nats.connect(natsUrl)) {
                JetStream js = nc.jetStream();
                PullSubscribeOptions options = PullSubscribeOptions.builder()
                        .stream(stream).durable("chat")
                        .configuration(ConsumerConfiguration.builder().ackWait(Duration.ofSeconds(30)).maxDeliver(5).build())
                        .build();
                JetStreamSubscription sub = js.subscribe(subject, options);   // fails until the stream exists
                log.info("listening to {} on stream {}", subject, stream);
                while (true) {
                    for (Message m : sub.fetch(10, Duration.ofSeconds(2))) {
                        try {
                            handle(m.getSubject(), m.getData());
                            m.ack();   // only after the database commit
                        } catch (Exception e) {
                            log.error("could not handle {}: {}", m.getSubject(), e.toString());
                            m.nak();   // NATS delivers it again, up to 5 times
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("{}: {}", stream, e.toString());
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    void handle(String subject, byte[] data) throws Exception {
        JsonNode ev = mapper.readTree(data);
        String eventId = ev.path("meta").path("eventId").asText("");
        if (eventId.isEmpty()) {
            log.warn("event without an id skipped");
            return;
        }
        tx.executeWithoutResult(status -> {
            // The marker and the change commit together, so a repeated event is recognised and skipped.
            int first = jdbc.update("INSERT INTO processed_events (event_id, event_type) VALUES (?::uuid, ?) ON CONFLICT DO NOTHING",
                    eventId, subject);
            if (first == 0) {
                log.info("duplicate {} {} skipped", subject, eventId);
                return;
            }
            switch (subject) {
                case "member.created", "member.updated" -> {
                    JsonNode m = ev.path("member");
                    directory.upsert(UUID.fromString(m.path("id").asText()), m.path("fullName").asText(),
                            m.path("avatarUrl").asText(""), m.path("isActive").asBoolean(false), m.path("version").asLong(1));
                }
                case "member.deactivated" ->{ jdbc.update("""
                        INSERT INTO member_cache (member_id, full_name, avatar_url, is_active, version)
                        VALUES (?::uuid, '(former member)', NULL, false, ?)
                        ON CONFLICT (member_id) DO UPDATE SET is_active = false, version = EXCLUDED.version, updated_at = now()
                        WHERE member_cache.version < EXCLUDED.version""",
                        ev.path("memberId").asText(), (int) ev.path("version").asLong(1));
                        realtime.disconnect(UUID.fromString(ev.path("memberId").asText()));}
                case "project.member_added" -> projectMemberAdded(ev);
                case "project.member_removed" -> projectMemberRemoved(ev);
                default -> { }
            }
        });
    }

    private static Set<String> parseRoles(String csv) {
        Set<String> roles = new LinkedHashSet<>();
        Arrays.stream(csv.split(",")).filter(s -> !s.isBlank()).forEach(roles::add);
        return roles;
    }

    private void projectMemberAdded(JsonNode ev) {
        String key = ev.path("projectKey").asText();
        if (!PROJECT_KEY.matcher(key).matches()) return;
        String role = ev.path("role").asText().replace("PROJECT_ROLE_", "");
        UUID member = UUID.fromString(ev.path("memberId").asText());
        String projectId = ev.path("meta").path("projectId").asText("");

        jdbc.update("INSERT INTO channels (kind, name, project_id) VALUES ('PROJECT', ?, ?) ON CONFLICT (name) WHERE kind = 'PROJECT' DO NOTHING",
                key, projectId.isEmpty() ? null : UUID.fromString(projectId));
        UUID channel = jdbc.queryForObject("SELECT id FROM channels WHERE kind = 'PROJECT' AND name = ?", UUID.class, key);

        List<String> existing = jdbc.queryForList("SELECT roles FROM channel_members WHERE channel_id = ? AND member_id = ?",
                String.class, channel, member);
        Set<String> roles = parseRoles(existing.isEmpty() ? "" : existing.get(0));
        roles.add(role);
        jdbc.update("""
                INSERT INTO channel_members (channel_id, member_id, last_read_message_id, roles)
                VALUES (?, ?, COALESCE((SELECT max(id) FROM messages WHERE channel_id = ?), 0), ?)
                ON CONFLICT (channel_id, member_id) DO UPDATE SET roles = EXCLUDED.roles""",
                channel, member, channel, String.join(",", roles));
    }

    private void projectMemberRemoved(JsonNode ev) {
        String key = ev.path("projectKey").asText();
        if (!PROJECT_KEY.matcher(key).matches()) return;
        String role = ev.path("role").asText().replace("PROJECT_ROLE_", "");
        UUID member = UUID.fromString(ev.path("memberId").asText());

        List<UUID> rooms = jdbc.queryForList("SELECT id FROM channels WHERE kind = 'PROJECT' AND name = ?", UUID.class, key);
        if (rooms.isEmpty()) return;
        UUID room = rooms.get(0);
        List<String> existing = jdbc.queryForList("SELECT roles FROM channel_members WHERE channel_id = ? AND member_id = ?",
                String.class, room, member);
        if (existing.isEmpty()) return;
        Set<String> roles = parseRoles(existing.get(0));
        roles.remove(role);
        if (!roles.isEmpty()) {
            // still holds another role in this project: stays in the room
            jdbc.update("UPDATE channel_members SET roles = ? WHERE channel_id = ? AND member_id = ?",
                    String.join(",", roles), room, member);
            return;
        }
        // lost their last role: out of the room AND out of every task thread of this project
        jdbc.update("DELETE FROM channel_members WHERE channel_id = ? AND member_id = ?", room, member);
        jdbc.update("""
                DELETE FROM channel_members WHERE member_id = ?
                AND channel_id IN (SELECT id FROM channels WHERE kind = 'TASK' AND task_key LIKE ?)""",
                member, key + "-%");
    }
}