package com.pbl4.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

/** Registers {@code /ws/classroom}, enables the scheduled sweeps and sets WebSocket buffer limits. */
@Configuration
@EnableWebSocket
@EnableScheduling
public class MediaWebSocketConfig implements WebSocketConfigurer {
    private final MediaWebSocketHandler handler;

    @Value("${app.allowed-origins:http://127.0.0.1:*,http://localhost:*,https://127.0.0.1:*,https://localhost:*,https://*.trycloudflare.com}")
    private String[] allowedOrigins;

    public MediaWebSocketConfig(MediaWebSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/classroom").setAllowedOriginPatterns(allowedOrigins);
    }

    @Bean
    public ServletServerContainerFactoryBean webSocketContainer() {
        var bean = new ServletServerContainerFactoryBean();
        bean.setMaxBinaryMessageBufferSize(256_001);
        bean.setMaxTextMessageBufferSize(4096);
        bean.setAsyncSendTimeout(2000L);
        return bean;
    }
}
