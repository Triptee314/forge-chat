package forge.chat.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.chat.auth.Caller;
import forge.chat.auth.TokenVerifier;
import forge.chat.members.MemberDirectory;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
public class ChatSocket extends TextWebSocketHandler {
    public static final int MAX_FRAME = 8192;

    private final TokenVerifier verifier;
    private final MemberDirectory directory;
    private final Realtime rt;
    private final ObjectMapper mapper;

    public ChatSocket(TokenVerifier verifier, MemberDirectory directory, Realtime rt, ObjectMapper mapper) {
        this.verifier = verifier;
        this.directory = directory;
        this.rt = rt;
        this.mapper = mapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        // Sending from several threads at once is not safe, so every send goes through this wrapper.
        session.getAttributes().put("out", new ConcurrentWebSocketSessionDecorator(session, 5000, 65536));
        // A connection that has not signed in within 5 seconds is dropped.
        rt.timers.schedule(() -> {
            if (session.getAttributes().get("caller") == null) close(session, CloseStatus.POLICY_VIOLATION.withReason("sign in first"));
        }, 5, TimeUnit.SECONDS);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        if (message.getPayloadLength() > MAX_FRAME) {
            close(session, CloseStatus.TOO_BIG_TO_PROCESS);
            return;
        }
        if (tooFast(session)) {
            close(session, CloseStatus.POLICY_VIOLATION.withReason("too many messages"));
            return;
        }
        JsonNode m;
        try {
            m = mapper.readTree(message.getPayload());
        } catch (Exception e) {
            return;   // not JSON: ignore it
        }
        String type = m.path("type").asText("");
        Caller caller = (Caller) session.getAttributes().get("caller");

        if (caller == null) {   // the only thing allowed before signing in is "auth"
            if (type.equals("auth")) authenticate(session, m.path("token").asText(""));
            else close(session, CloseStatus.POLICY_VIOLATION.withReason("sign in first"));
            return;
        }
        switch (type) {
            case "typing" -> typing(session, caller, m.path("channel").asText(""));
            case "ping" -> rt.send(out(session), Map.of("type", "pong"));
            default -> { }
        }
    }

    private void authenticate(WebSocketSession session, String token) {
        Caller caller = token.isEmpty() ? null : verifier.verify(token);
        if (caller == null || !directory.isActive(caller.id())) {
            close(session, CloseStatus.POLICY_VIOLATION.withReason("not allowed"));
            return;
        }
        session.getAttributes().put("caller", caller);
        WebSocketSession out = out(session);
        boolean cameOnline = rt.register(caller.id(), out);

        // when the token expires, so does the connection. The browser reconnects with a fresh token.
        long ms = Math.max(1000, Duration.between(Instant.now(), caller.expires()).toMillis());
        rt.timers.schedule(() -> close(session, CloseStatus.POLICY_VIOLATION.withReason("token expired")), ms, TimeUnit.MILLISECONDS);

        rt.send(out, Map.of("type", "ready", "member_id", caller.id()));
        rt.send(out, Map.of("type", "presence_snapshot", "online", rt.onlineAmong(rt.peers(caller.id()))));
        if (cameOnline) rt.presenceChanged(caller.id(), true);
    }

    @SuppressWarnings("unchecked")
    private void typing(WebSocketSession session, Caller caller, String channelText) {
        UUID channel;
        try {
            channel = UUID.fromString(channelText);
        } catch (IllegalArgumentException e) {
            return;
        }
        if (!rt.isMember(caller.id(), channel)) return;   // typing in a channel that is not yours says nothing
        Map<String, Long> last = (Map<String, Long>) session.getAttributes().computeIfAbsent("typing", k -> new ConcurrentHashMap<String, Long>());
        long now = System.currentTimeMillis();
        Long before = last.get(channelText);
        if (before != null && now - before < 1500) return;   // at most one typing signal per 1.5 seconds
        last.put(channelText, now);
        var others = rt.channelMembers(channel).stream().filter(id -> !id.equals(caller.id())).toList();
        rt.sendTo(others, Map.of("type", "typing", "channel", channel,
                "member", Map.of("id", caller.id(), "name", rt.nameOf(caller.id()))));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Caller caller = (Caller) session.getAttributes().get("caller");
        if (caller == null) return;
        if (rt.unregister(caller.id(), out(session))) rt.presenceChanged(caller.id(), false);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable error) {
        close(session, CloseStatus.SERVER_ERROR);
    }

    private WebSocketSession out(WebSocketSession session) {
        return (WebSocketSession) session.getAttributes().get("out");
    }

    /** More than 60 frames in 10 seconds is not a person typing. */
    private boolean tooFast(WebSocketSession session) {
        long now = System.currentTimeMillis();
        long[] window = (long[]) session.getAttributes().computeIfAbsent("window", k -> new long[]{now, 0});
        synchronized (window) {
            if (now - window[0] > 10_000) {
                window[0] = now;
                window[1] = 0;
            }
            return ++window[1] > 60;
        }
    }

    private void close(WebSocketSession session, CloseStatus status) {
        try {
            session.close(status);
        } catch (Exception ignored) {
            // already closed
        }
    }
}