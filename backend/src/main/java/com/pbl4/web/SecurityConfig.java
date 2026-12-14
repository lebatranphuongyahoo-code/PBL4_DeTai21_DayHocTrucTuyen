package com.pbl4.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.filter.OncePerRequestFilter;

/** Stateless bearer-token security: public auth/static paths, everything else requires a valid session. */
@Configuration
public class SecurityConfig {
    /**
     * Same-origin app: scripts only from self; inline styles are allowed because React sets style attributes;
     * blob:/data: images carry screen frames; ws:/wss: is the classroom socket.
     */
    static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
        + "img-src 'self' blob: data:; connect-src 'self' ws: wss:; font-src 'self'; media-src 'self' blob:; "
        + "object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'";

    @Bean
    SecurityFilterChain security(HttpSecurity http, Database db) throws Exception {
        // Only Authorization bearer headers authenticate requests; cookies are never credentials.
        return http.csrf(c -> c.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .formLogin(c -> c.disable())
            .httpBasic(c -> c.disable())
            .logout(c -> c.disable())
            .headers(h -> h
                .contentSecurityPolicy(csp -> csp.policyDirectives(CSP))
                .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN))
                .permissionsPolicyHeader(p -> p.policy("microphone=(self), display-capture=(self)")))
            .authorizeHttpRequests(a -> a
                .requestMatchers("/", "/index.html", "/styles.css", "/styles/**", "/assets/**", "/audio-capture.js", "/favicon.ico",
                    "/error", "/api/health", "/api/auth/register", "/api/auth/login", "/api/auth/session",
                    "/ws/classroom").permitAll()
                .anyRequest().authenticated())
            .exceptionHandling(e -> e.authenticationEntryPoint((req, res, error) -> {
                res.setStatus(401);
                res.setContentType("application/json;charset=UTF-8");
                res.getWriter().write("{\"ok\":false,\"message\":\"Cần đăng nhập để tiếp tục.\"}");
            }))
            .addFilterBefore(new BearerTokenFilter(db), UsernamePasswordAuthenticationFilter.class)
            .build();
    }

    /** Looks the bearer token up in the database on every request, so revoked sessions stop working at once. */
    private static final class BearerTokenFilter extends OncePerRequestFilter {
        private final Database db;

        BearerTokenFilter(Database db) {
            this.db = db;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws IOException, ServletException {
            String header = req.getHeader("Authorization");
            if (header != null && header.startsWith("Bearer ") && header.length() < 128) {
                try {
                    Database.Account account = db.sessionAccount(AuthService.tokenHash(header.substring(7)));
                    if (account != null) {
                        String authority = switch (account.role()) {
                            case "ADMIN" -> "ROLE_ADMIN";
                            case "TEACHER" -> "ROLE_TEACHER";
                            default -> "ROLE_USER";
                        };
                        SecurityContextHolder.getContext().setAuthentication(
                            new UsernamePasswordAuthenticationToken(account, null,
                                List.of(new SimpleGrantedAuthority(authority))));
                    }
                } catch (SQLException e) {
                    res.setStatus(503);
                    res.setContentType("application/json;charset=UTF-8");
                    res.getWriter().write("{\"ok\":false,\"message\":\"Hệ thống đang bận, hãy thử lại.\"}");
                    return;
                }
            }
            chain.doFilter(req, res);
        }
    }
}
