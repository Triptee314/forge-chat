package forge.chat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class Views {
    private Views() {}

    public record Person(UUID id, String name, String avatarUrl) {}

    public record ChannelRef(UUID id, String kind, String title) {}

    public record ChannelView(UUID id, String kind, String title, String taskKey,
                              long unread, String lastMessage, Instant lastAt) {}

    public record MessageView(long id, UUID channelId, Person author, String body, Instant createdAt,
                              List<Person> mentions, List<String> taskKeys) {}
}