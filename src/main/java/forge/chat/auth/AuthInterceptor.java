package forge.chat.auth;

import forge.chat.members.MemberDirectory;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** Runs before every /api/chat request. No valid token, no entry. */
@Component
public class AuthInterceptor implements HandlerInterceptor {
    public static final String ATTR = "forge.caller";
    private final TokenVerifier verifier;
    private final MemberDirectory directory;

    public AuthInterceptor(TokenVerifier verifier, MemberDirectory directory) {
        this.verifier = verifier;
        this.directory = directory;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws Exception {
        String header = req.getHeader("Authorization");
        String token = header != null && header.regionMatches(true, 0, "Bearer ", 0, 7) ? header.substring(7).trim() : "";
        Caller caller = token.isEmpty() ? null : verifier.verify(token);
        if (caller == null) return deny(res, 401, "Sign in required");
        // A deactivated member's token may still be unexpired for a few minutes: check the cache too.
        if (!directory.isActive(caller.id())) return deny(res, 403, "Account is deactivated");
        req.setAttribute(ATTR, caller);
        return true;
    }

    private boolean deny(HttpServletResponse res, int status, String message) throws Exception {
        res.setStatus(status);
        res.setContentType("application/json");
        res.getWriter().write("{\"error\":\"" + message + "\"}");
        return false;
    }
}