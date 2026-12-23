package forge.chat.realtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/** Who is online right now, and a way to send something to them. Held in memory only. */
@Component
public class Realtime {
    private static final Logger log = LoggerFactory.getLogger(Realtime.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Map<UUID, Set<WebSocketSession>> online = new ConcurrentHashMap<>();
    public final ScheduledExecutorService timers = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "chat-timers");
        t.setDaemon(true);
        return t;
    });

    public Realtime(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    // ---------- who is online ----------

    /** True if this is the member's first open connection: they just came online. */
    public synchronized boolean register(UUID member, WebSocketSession session) {
        Set<WebSocketSession> set = online.computeIfAbsent(member, k -> ConcurrentHashMap.newKeySet());
        boolean first = set.isEmpty();
        set.add(session);
        return first;
    }

    /** True if that was the member's last connection: they just went offline. */
    public synchronized boolean unregister(UUID member, WebSocketSession session) {
        Set<WebSocketSession> set = online.get(member);
        if (set == null) return false;
        set.remove(session);
        if (!set.isEmpty()) return false;
        online.remove(member);
        return true;
    }

    /** Used when an account is deactivated: drop every open connection of that member. */
    public void disconnect(UUID member) {
        Set<WebSocketSession> set = online.get(member);
        if (set == null) return;
        for (WebSocketSession s : set) {
            try {
                s.close(CloseStatus.POLICY_VIOLATION.withReason("account deactivated"));
            } catch (Exception ignored) {
                // already closed
            }
        }
    }

    // ---------- questions the database answers ----------

    public boolean isMember(UUID member, UUID channel) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM channel_members WHERE channel_id = ? AND member_id = ?",
                Integer.class, channel, member);
        return n != null && n > 0;
    }

    public List<UUID> channelMembers(UUID channel) {
        return jdbc.queryForList("SELECT member_id FROM channel_members WHERE channel_id = ?", UUID.class, channel);
    }

    /** Everyone who shares at least one channel with this member. They are who may see their presence. */
    public List<UUID> peers(UUID member) {
        return jdbc.queryForList("""
                SELECT DISTINCT b.member_id FROM channel_members a
                JOIN channel_members b ON b.channel_id = a.channel_id
                WHERE a.member_id = ? AND b.member_id <> ?""", UUID.class, member, member);
    }

    public String nameOf(UUID member) {
        List<String> rows = jdbc.queryForList("SELECT full_name FROM member_cache WHERE member_id = ?", String.class, member);
        return rows.isEmpty() ? "Someone" : rows.get(0);
    }

    // ---------- sending ----------

    public void send(WebSocketSession session, Object payload) {
        try {
            session.sendMessage(new TextMessage(mapper.writeValueAsString(payload)));
        } catch (Exception e) {
            log.debug("send failed: {}", e.toString());
            try {
                session.close(CloseStatus.SERVER_ERROR);
            } catch (Exception ignored) {
                // already closed
            }
        }
    }

    /** Send to every open connection of the given members. Offline members are simply skipped. */
    public void sendTo(Collection<UUID> members, Object payload) {
        for (UUID m : members) {
            Set<WebSocketSession> set = online.get(m);
            if (set == null) continue;
            for (WebSocketSession s : set) send(s, payload);
        }
    }

    public void presenceChanged(UUID member, boolean isOnline) {
        sendTo(peers(member), Map.of("type", "presence", "member_id", member, "online", isOnline));
    }

    public List<UUID> onlineAmong(Collection<UUID> members) {
        return members.stream().filter(online::containsKey).toList();
    }
}