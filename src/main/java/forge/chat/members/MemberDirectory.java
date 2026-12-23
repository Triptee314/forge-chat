package forge.chat.members;

import forge.chat.identity.IdentityClient;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class MemberDirectory {
    private static final Logger log = LoggerFactory.getLogger(MemberDirectory.class);
    private final JdbcTemplate jdbc;
    private final IdentityClient identity;

    public MemberDirectory(JdbcTemplate jdbc, IdentityClient identity) {
        this.jdbc = jdbc;
        this.identity = identity;
    }

    /** Write a member into the cache. The WHERE clause is the version rule: only a NEWER version wins. */
    public void upsert(UUID id, String name, String avatar, boolean active, long version) {
        jdbc.update("""
                INSERT INTO member_cache (member_id, full_name, avatar_url, is_active, version, updated_at)
                VALUES (?, ?, ?, ?, ?, now())
                ON CONFLICT (member_id) DO UPDATE
                SET full_name = EXCLUDED.full_name, avatar_url = EXCLUDED.avatar_url,
                    is_active = EXCLUDED.is_active, version = EXCLUDED.version, updated_at = now()
                WHERE member_cache.version < EXCLUDED.version""",
                id, name, avatar == null || avatar.isBlank() ? null : avatar, active, (int) version);
    }

    /** true / false if we know the member, null if the cache has never seen them. */
    public Boolean activeFlag(UUID id) {
        List<Boolean> rows = jdbc.queryForList("SELECT is_active FROM member_cache WHERE member_id = ?", Boolean.class, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Only "false" when we KNOW the member is deactivated. Unknown members are looked up once. */
    public boolean isActive(UUID id) {
        Boolean flag = activeFlag(id);
        if (flag == null && ensure(id)) flag = activeFlag(id);
        return flag == null || flag;
    }

    /** One-off lookup from Identity for a member the cache has not seen yet. */
    public boolean ensure(UUID id) {
        try {
            var m = identity.getMember(id.toString());
            upsert(id, m.getFullName(), m.getAvatarUrl(), m.getIsActive(), m.getVersion());
            return true;
        } catch (Exception e) {
            log.warn("could not look up member {}: {}", id, e.toString());
            return false;
        }
    }

    /** Fill the cache with everyone Identity knows. Best effort: events keep it fresh afterwards. */
    public void backfill() {
        try {
            String token = "";
            int count = 0;
            do {
                var page = identity.listSummaries(token);
                for (var m : page.getMembersList()) {
                    upsert(UUID.fromString(m.getId()), m.getFullName(), m.getAvatarUrl(), m.getIsActive(), m.getVersion());
                    count++;
                }
                token = page.getNextPageToken();
            } while (!token.isEmpty());
            log.info("member cache backfill done ({} members)", count);
        } catch (Exception e) {
            log.warn("member backfill skipped: {}", e.toString());
        }
    }
}