package forge.chat;

import forge.chat.auth.AuthInterceptor;
import forge.chat.auth.Caller;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ChatController {
    record OpenDm(UUID memberId) {}
    record NewMessage(String body) {}
    record ReadMark(Long messageId) {}

    private final ChatService chat;

    public ChatController(ChatService chat) {
        this.chat = chat;
    }

    @GetMapping("/health")
    public Map<String, Boolean> health() {
        return Map.of("ok", true);
    }

    @GetMapping("/api/chat/channels")
    public List<Views.ChannelView> channels(@RequestAttribute(AuthInterceptor.ATTR) Caller c) {
        return chat.list(c);
    }

    @GetMapping("/api/chat/people")
    public List<Views.Person> people(@RequestAttribute(AuthInterceptor.ATTR) Caller c) {
        return chat.people(c);
    }

    @PostMapping("/api/chat/channels/project/{key}")
    public Views.ChannelRef project(@PathVariable String key, @RequestAttribute(AuthInterceptor.ATTR) Caller c) {
        return chat.openProject(c, key);
    }

    @PostMapping("/api/chat/channels/task/{key}")
    public Views.ChannelRef task(@PathVariable String key, @RequestAttribute(AuthInterceptor.ATTR) Caller c) {
        return chat.openTask(c, key);
    }

    @PostMapping("/api/chat/channels/dm")
    public Views.ChannelRef dm(@RequestBody OpenDm body, @RequestAttribute(AuthInterceptor.ATTR) Caller c) {
        if (body == null || body.memberId() == null) throw new ApiException(400, "member_id is required");
        return chat.openDm(c, body.memberId());
    }

    @GetMapping("/api/chat/channels/{id}/messages")
    public List<Views.MessageView> messages(@PathVariable UUID id, @RequestParam(required = false) Long before,
                                            @RequestParam(defaultValue = "50") int limit,
                                            @RequestAttribute(AuthInterceptor.ATTR) Caller c) {
        return chat.messages(c, id, before, limit);
    }

    @PostMapping("/api/chat/channels/{id}/messages")
    public Views.MessageView send(@PathVariable UUID id, @RequestBody NewMessage body,
                                  @RequestAttribute(AuthInterceptor.ATTR) Caller c) {
        return chat.post(c, id, body == null ? null : body.body());
    }

    @PostMapping("/api/chat/channels/{id}/read")
    public Map<String, Boolean> read(@PathVariable UUID id, @RequestBody ReadMark body,
                                     @RequestAttribute(AuthInterceptor.ATTR) Caller c) {
        if (body == null || body.messageId() == null) throw new ApiException(400, "message_id is required");
        chat.markRead(c, id, body.messageId());
        return Map.of("ok", true);
    }
}