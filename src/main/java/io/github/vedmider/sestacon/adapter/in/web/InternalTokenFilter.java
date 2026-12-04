package io.github.vedmider.sestacon.adapter.in.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Shared internal token for {@code /api/**} (dylext S5.32 UC-G32.1): when {@code app.security.internal-token} is set,
 * a caller must present it in {@code X-Sestacon-Token}; loopback callers are exempt unless
 * {@code app.security.loopback-bypass=false}. Without a token nothing changes.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class InternalTokenFilter extends OncePerRequestFilter {

    static final String HEADER = "X-Sestacon-Token";
    private static final Logger log = LoggerFactory.getLogger(InternalTokenFilter.class);

    private final byte[] token;
    private final boolean loopbackBypass;

    public InternalTokenFilter(@Value("${app.security.internal-token:}") String token,
                               @Value("${app.security.loopback-bypass:true}") boolean loopbackBypass) {
        this.token = token == null ? new byte[0] : token.trim().getBytes(StandardCharsets.UTF_8);
        this.loopbackBypass = loopbackBypass;
        if (this.token.length == 0) {
            log.warn("event=security_open app.security.internal-token is unset: /api accepts direct callers and "
                    + "self-asserted X-Roles");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return token.length == 0 || !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (loopbackBypass && isLoopback(request.getRemoteAddr()) || matches(request.getHeader(HEADER))) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"Unauthorized\",\"status\":401,"
                + "\"detail\":\"missing or invalid " + HEADER + "\"}");
    }

    private boolean matches(String presented) {
        return presented != null
                && MessageDigest.isEqual(presented.trim().getBytes(StandardCharsets.UTF_8), token);
    }

    private static boolean isLoopback(String addr) {
        return addr != null && (addr.startsWith("127.") || addr.equals("::1") || addr.equals("0:0:0:0:0:0:0:1"));
    }
}
