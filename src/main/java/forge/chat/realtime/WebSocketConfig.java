package forge.chat.realtime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {
    private final ChatSocket socket;
    private final String[] origins;

    public WebSocketConfig(ChatSocket socket, @Value("${forge.allowed-origins}") String origins) {
        this.socket = socket;
        this.origins = origins.split(",");
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Only our own web app may open a connection from a browser.
        registry.addHandler(socket, "/ws/chat").setAllowedOriginPatterns(origins);
    }

    @Bean
    public ServletServerContainerFactoryBean webSocketContainer() {
        ServletServerContainerFactoryBean c = new ServletServerContainerFactoryBean();
        c.setMaxTextMessageBufferSize(ChatSocket.MAX_FRAME);
        c.setMaxSessionIdleTimeout(120_000L);   // the browser sends a ping every 30 seconds, so a dead connection goes in 2 minutes
        return c;
    }
}