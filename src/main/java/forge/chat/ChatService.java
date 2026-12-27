package forge.chat;
import forge.chat.realtime.Realtime;
import forge.chat.auth.Caller;
import forge.chat.identity.TrackerClient;
import forge.chat.members.MemberDirectory;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ChatService {
    private static final Pattern PROJECT_KEY = Pattern.compile("^[A-Z]{2,10}$");
    private static final Pattern TASK_KEY = Pattern.compile("^[A-Z]{2,10}-[0-9]{1,9}$");
    private static final Pattern MENTION = Pattern.compile("@([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})");
    private static final Pattern TASK_REF = Pattern.compile("(?<![A-Za-z0-9-])([A-Z]{2,10}-[0-9]{1,9})(?![A-Za-z0-9])");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TrackerClient tracker;
    private final MemberDirectory directory;
    private final Realtime realtime;
    public ChatService(JdbcTemplate jdbc, TransactionTemplate tx, TrackerClient tracker, MemberDirectory directory, Realtime realtime) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.tracker = tracker;
        this.directory = directory;
        this.realtime = realtime;
    }

    // ---------- small helpers ----------

    private UUID findOne(String sql, Object... args) {
        List<UUID> rows = jdbc.queryForList(sql, UUID.class, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean isMember(UUID member, UUID channel) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM channel_members WHERE channel_id = ? AND member_id = ?",
                Integer.class, channel, member);
        return n != null && n > 0;
    }

    /** Not a member means "no such channel": we never confirm that a channel exists to someone outside it. */
    private void requireMember(UUID member, UUID channel) {
        if (!isMember(member, channel)) throw new ApiException(404, "Channel not found");
    }

    /** Join a channel. A new member starts with everything already there counted as read. */
    private void join(UUID channel, UUID member, String roles) {
        jdbc.update("""
                INSERT INTO channel_members (channel_id, member_id, last_read_message_id, roles)
                VALUES (?, ?, COALESCE((SELECT max(id) FROM messages WHERE channel_id = ?), 0), ?)
                ON CONFLICT DO NOTHING""", channel, member, channel, roles);
    }

    // ---------- opening channels ----------

    public Views.ChannelRef openProject(Caller c, String key) {
        if (!PROJECT_KEY.matcher(key).matches()) throw new ApiException(400, "A project key looks like CHK");
        UUID room = findOne("SELECT id FROM channels WHERE kind = 'PROJECT' AND name = ?", key);
        if (room == null) throw new ApiException(404, "Project room not found");
               if (!isMember(c.id(), room)) {
            boolean agentMayPost = c.bot() && c.scopes().contains("chat:post");   // only the standup agent's token has this scope
            if (!c.admin() && !agentMayPost) throw new ApiException(404, "Project room not found");
            join(room, c.id(), "");
        }
        return new Views.ChannelRef(room, "PROJECT", key);
    }

    public Views.ChannelRef openTask(Caller c, String key) {
        if (!TASK_KEY.matcher(key).matches()) throw new ApiException(400, "A task key looks like CHK-142");
        tracker.requireTask(c.token(), key);   // Tracker decides: does the task exist, and may this person see it?
        jdbc.update("INSERT INTO channels (kind, task_key) VALUES ('TASK', ?) ON CONFLICT (task_key) WHERE kind = 'TASK' DO NOTHING", key);
        UUID channel = findOne("SELECT id FROM channels WHERE kind = 'TASK' AND task_key = ?", key);
        join(channel, c.id(), "");
        return new Views.ChannelRef(channel, "TASK", key);
    }

    public Views.ChannelRef openDm(Caller c, UUID other) {
        if (other.equals(c.id())) throw new ApiException(400, "You cannot message yourself");
        Boolean active = directory.activeFlag(other);
        if (active == null && directory.ensure(other)) active = directory.activeFlag(other);
        if (active == null || !active) throw new ApiException(404, "Member not found");
        String a = c.id().toString();
        String b = other.toString();
        String pair = a.compareTo(b) < 0 ? a + ":" + b : b + ":" + a;   // the same two people always get the same channel
        jdbc.update("INSERT INTO channels (kind, dm_pair_key) VALUES ('DM', ?) ON CONFLICT (dm_pair_key) DO NOTHING", pair);
        UUID channel = findOne("SELECT id FROM channels WHERE dm_pair_key = ?", pair);
        join(channel, c.id(), "");
        join(channel, other, "");
        return new Views.ChannelRef(channel, "DM", "Direct message");
    }

    // ---------- lists ----------

    public List<Views.ChannelView> list(Caller c) {
        return jdbc.query("""
                SELECT c.id, c.kind, c.name, c.task_key,
                       (SELECT count(*) FROM messages m WHERE m.channel_id = c.id
                          AND m.id > cm.last_read_message_id AND m.author_id <> cm.member_id) AS unread,
                       left(lm.body, 80) AS last_body, lm.created_at AS last_at, oc.full_name AS other_name
                FROM channel_members cm
                JOIN channels c ON c.id = cm.channel_id
                LEFT JOIN LATERAL (SELECT body, created_at FROM messages WHERE channel_id = c.id ORDER BY id DESC LIMIT 1) lm ON true
                LEFT JOIN channel_members other ON c.kind = 'DM' AND other.channel_id = c.id AND other.member_id <> cm.member_id
                LEFT JOIN member_cache oc ON oc.member_id = other.member_id
                WHERE cm.member_id = ?
                ORDER BY COALESCE(lm.created_at, c.created_at) DESC""",
                (rs, i) -> {
                    String kind = rs.getString("kind");
                    String title = switch (kind) {
                        case "PROJECT" -> rs.getString("name");
                        case "TASK" -> rs.getString("task_key");
                        default -> rs.getString("other_name") != null ? rs.getString("other_name") : "Direct message";
                    };
                    Timestamp last = rs.getTimestamp("last_at");
                    return new Views.ChannelView(rs.getObject("id", UUID.class), kind, title, rs.getString("task_key"),
                            rs.getLong("unread"), rs.getString("last_body"), last == null ? null : last.toInstant());
                }, c.id());
    }

    public List<Views.Person> people(Caller c) {
        return jdbc.query("SELECT member_id, full_name, avatar_url FROM member_cache WHERE is_active AND member_id <> ? ORDER BY full_name",
                (rs, i) -> new Views.Person(rs.getObject("member_id", UUID.class), rs.getString("full_name"), rs.getString("avatar_url")),
                c.id());
    }

    // ---------- messages ----------

    public List<Views.MessageView> messages(Caller c, UUID channel, Long before, int limit) {
        requireMember(c.id(), channel);
        int n = Math.max(1, Math.min(limit, 100));
        return loadMessages("m.channel_id = ? AND m.id < ?", n, channel, before == null ? Long.MAX_VALUE : before);
    }

    public Views.MessageView post(Caller c, UUID channel, String raw) {
        String body = raw == null ? "" : raw.trim();
        if (body.isEmpty() || body.length() > 4000) throw new ApiException(400, "A message is 1 to 4000 characters");
        requireMember(c.id(), channel);

        long id = tx.execute(status -> {
            Long messageId = jdbc.queryForObject(
                    "INSERT INTO messages (channel_id, author_id, body) VALUES (?, ?, ?) RETURNING id", Long.class, channel, c.id(), body);

            // @<member id>: only people we know and who are active count as mentions
            Set<UUID> mentioned = new LinkedHashSet<>();
            Matcher m = MENTION.matcher(body);
            while (m.find()) mentioned.add(UUID.fromString(m.group(1)));
            for (UUID who : mentioned) {
                if (Boolean.TRUE.equals(directory.activeFlag(who))) {
                    jdbc.update("INSERT INTO message_mentions (message_id, member_id) VALUES (?, ?) ON CONFLICT DO NOTHING", messageId, who);
                }
            }
            // CHK-142: only counts as a link when a project room for CHK exists
            Matcher t = TASK_REF.matcher(body);
            while (t.find()) {
                String taskKey = t.group(1);
                String project = taskKey.substring(0, taskKey.indexOf('-'));
                if (findOne("SELECT id FROM channels WHERE kind = 'PROJECT' AND name = ?", project) != null) {
                    jdbc.update("INSERT INTO message_task_links (message_id, task_key) VALUES (?, ?) ON CONFLICT DO NOTHING", messageId, taskKey);
                }
            }
            // what you wrote yourself is already read
            jdbc.update("UPDATE channel_members SET last_read_message_id = GREATEST(last_read_message_id, ?) WHERE channel_id = ? AND member_id = ?",
                    messageId, channel, c.id());
            return messageId;
        });
        Views.MessageView view = loadMessages("m.id = ?", 1, id).get(0);
        // tell everyone in the channel who is online right now. This is after the commit, so it is really saved.
        realtime.sendTo(realtime.channelMembers(channel), Map.of("type", "message", "message", view));
        return view;
    }

    public void markRead(Caller c, UUID channel, long messageId) {
        requireMember(c.id(), channel);
        jdbc.update("UPDATE channel_members SET last_read_message_id = GREATEST(last_read_message_id, ?) WHERE channel_id = ? AND member_id = ?",
                messageId, channel, c.id());
    }

    /** Newest-first query, with mentions and task links attached, returned oldest-first. */
    private List<Views.MessageView> loadMessages(String where, int limit, Object... args) {
        List<Object> params = new ArrayList<>(List.of(args));
        params.add(limit);
        List<Views.MessageView> rows = jdbc.query("""
                SELECT m.id, m.channel_id, m.author_id, m.body, m.created_at, mc.full_name, mc.avatar_url
                FROM messages m LEFT JOIN member_cache mc ON mc.member_id = m.author_id
                WHERE """ + " " + where + " ORDER BY m.id DESC LIMIT ?",
                (rs, i) -> new Views.MessageView(rs.getLong("id"), rs.getObject("channel_id", UUID.class),
                        new Views.Person(rs.getObject("author_id", UUID.class),
                                rs.getString("full_name") != null ? rs.getString("full_name") : "Someone", rs.getString("avatar_url")),
                        rs.getString("body"), rs.getTimestamp("created_at").toInstant(), List.of(), List.of()),
                params.toArray());
        if (rows.isEmpty()) return rows;

        List<Long> ids = rows.stream().map(Views.MessageView::id).toList();
        String marks = ids.stream().map(x -> "?").collect(Collectors.joining(","));
        Map<Long, List<Views.Person>> mentions = new HashMap<>();
        Map<Long, List<String>> links = new HashMap<>();
        jdbc.query("SELECT mm.message_id, mm.member_id, COALESCE(mc.full_name, 'Someone') AS name FROM message_mentions mm "
                        + "LEFT JOIN member_cache mc ON mc.member_id = mm.member_id WHERE mm.message_id IN (" + marks + ")",
                (RowCallbackHandler) rs -> mentions.computeIfAbsent(rs.getLong("message_id"), k -> new ArrayList<>())
                        .add(new Views.Person(rs.getObject("member_id", UUID.class), rs.getString("name"), null)),
                ids.toArray());
        jdbc.query("SELECT message_id, task_key FROM message_task_links WHERE message_id IN (" + marks + ")",
                (RowCallbackHandler) rs -> links.computeIfAbsent(rs.getLong("message_id"), k -> new ArrayList<>()).add(rs.getString("task_key")),
                ids.toArray());

        List<Views.MessageView> out = new ArrayList<>();
        for (Views.MessageView r : rows) {
            out.add(new Views.MessageView(r.id(), r.channelId(), r.author(), r.body(), r.createdAt(),
                    mentions.getOrDefault(r.id(), List.of()), links.getOrDefault(r.id(), List.of())));
        }
        Collections.reverse(out);
        return out;
    }
}