package com.pbl4.web;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    private static final Logger log = LoggerFactory.getLogger(MediaWebSocketConfig.class);

    private final MediaWebSocketHandler handler;

    @Value("${app.allowed-origins:http://127.0.0.1:*,http://localhost:*,https://127.0.0.1:*,https://localhost:*}")
    private String[] allowedOrigins;

    public MediaWebSocketConfig(MediaWebSocketHandler handler) {
        this.handler = handler;
    }

    /** Warns when a pattern wildcards the host part (a port wildcard such as {@code localhost:*} is fine). */
    @PostConstruct
    void warnAboutWildcardHosts() {
        for (String pattern : allowedOrigins) {
            String host = pattern.strip().replaceFirst("^[A-Za-z][A-Za-z0-9+.-]*://", "");
            int slash = host.indexOf('/');
            if (slash >= 0) {
                host = host.substring(0, slash);
            }
            int colon = host.lastIndexOf(':');
            if (colon >= 0 && !host.endsWith("]")) {
                host = host.substring(0, colon);
            }
            if (host.contains("*")) {
                log.warn("app.allowed-origins contains a wildcard host ({}). Any matching site can open media "
                    + "sockets for a logged-in user; list the exact origins instead.", pattern);
            }
        }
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
