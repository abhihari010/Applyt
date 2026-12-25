package com.apptracker.config;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.Refill;
import io.github.bucket4j.TimeMeter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rate limiting filter using token bucket algorithm
 * Protects authentication endpoints from brute force attacks, and the assistant from running up the model bill
 */
@Component
public class RateLimitingFilter extends OncePerRequestFilter {

    private static final String AGENT_CHAT = "/api/agent/chat";

    // Store buckets per IP address, or per user for the assistant
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final boolean trustProxyHeaders;
    // Tests replace this to move time forward.
    TimeMeter clock = TimeMeter.SYSTEM_MILLISECONDS;

    public RateLimitingFilter(
            @Value("${app.security.trust-proxy-headers:false}") boolean trustProxyHeaders) {
        this.trustProxyHeaders = trustProxyHeaders;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        // Decoded, as the controllers match it. The raw URI would let /api/auth/logi%6E skip the limit.
        String uri = UrlPathHelper.defaultInstance.getPathWithinApplication(request);

        // Apply rate limiting only to sensitive endpoints
        if (shouldRateLimit(uri)) {
            Bucket bucket = resolveBucket(getClientKey(request, uri), uri);

            ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
            if (probe.isConsumed()) {
                // Request allowed
                filterChain.doFilter(request, response);
            } else {
                // Rate limit exceeded
                response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                response.setContentType("application/json");
                response.getWriter().write("{\"error\":\"" + limitMessage(uri, probe) + "\"}");
            }
        } else {
            // No rate limiting for this endpoint
            filterChain.doFilter(request, response);
        }
    }

    private static String limitMessage(String uri, ConsumptionProbe probe) {
        Duration wait = Duration.ofNanos(probe.getNanosToWaitForRefill());
        // Only the daily limit can mean a wait of more than a minute here.
        if (uri.startsWith(AGENT_CHAT) && wait.compareTo(Duration.ofMinutes(1)) > 0) {
            long hours = wait.plusHours(1).minusNanos(1).toHours();
            return "You've reached the assistant's daily limit. Try again in "
                    + (hours == 1 ? "an hour." : hours + " hours.");
        }
        return "Too many requests. Please try again later.";
    }

    /**
     * Determine if the endpoint should be rate limited
     */
    private boolean shouldRateLimit(String uri) {
        return uri.startsWith("/api/auth/login") ||
                uri.startsWith("/api/auth/register") ||
                uri.startsWith("/api/auth/resend-verification-email") ||
                uri.startsWith("/api/forgot-password") ||
                uri.startsWith(AGENT_CHAT);
    }

    /**
     * Get or create a bucket for the client
     */
    private Bucket resolveBucket(String clientKey, String uri) {
        String key = clientKey + ":" + uri;
        return buckets.computeIfAbsent(key, k -> createBucket(uri));
    }

    /**
     * Create a new bucket with appropriate limits based on endpoint
     */
    private Bucket createBucket(String uri) {
        Bandwidth limit;

        if (uri.startsWith("/api/auth/login")) {
            // Login: 5 attempts per minute
            limit = Bandwidth.classic(5, Refill.intervally(5, Duration.ofMinutes(1)));
        } else if (uri.startsWith("/api/auth/register")) {
            // Registration: 3 attempts per hour
            limit = Bandwidth.classic(3, Refill.intervally(3, Duration.ofHours(1)));
        } else if (uri.startsWith("/api/auth/resend-verification-email")) {
            // Resend verification: 3 attempts per 15 minutes
            limit = Bandwidth.classic(3, Refill.intervally(3, Duration.ofMinutes(15)));
        } else if (uri.startsWith("/api/forgot-password")) {
            // Password reset: 3 attempts per hour
            limit = Bandwidth.classic(3, Refill.intervally(3, Duration.ofHours(1)));
        } else if (uri.startsWith(AGENT_CHAT)) {
            // Assistant: 10 messages per minute and 50 per day. Each one can make up to 6 model calls.
            // ponytail: in memory, so a restart resets the count. Move it to a table if the cap must be strict.
            return Bucket.builder()
                    .withCustomTimePrecision(clock)
                    .addLimit(Bandwidth.classic(10, Refill.intervally(10, Duration.ofMinutes(1))))
                    .addLimit(Bandwidth.classic(50, Refill.intervally(50, Duration.ofDays(1))))
                    .build();
        } else {
            // Default: 10 requests per minute
            limit = Bandwidth.classic(10, Refill.intervally(10, Duration.ofMinutes(1)));
        }

        return Bucket.builder()
                .addLimit(limit)
                .build();
    }

    /**
     * Who the limit applies to. The assistant costs money per user, so it counts by user: people sharing
     * an IP don't use up each other's messages, and changing IP doesn't reset the count.
     * JwtAuthFilter must run first.
     */
    private String getClientKey(HttpServletRequest request, String uri) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (uri.startsWith(AGENT_CHAT) && auth != null) {
            return "user:" + auth.getPrincipal();
        }
        return getClientIp(request);
    }

    /**
     * Extract client IP address from request
     */
    private String getClientIp(HttpServletRequest request) {
        String ip = request.getRemoteAddr();

        if (trustProxyHeaders) {
            String forwardedIp = request.getHeader("X-Forwarded-For");
            if (isBlankOrUnknown(forwardedIp)) {
                forwardedIp = request.getHeader("X-Real-IP");
            }
            if (!isBlankOrUnknown(forwardedIp)) {
                ip = forwardedIp;
            }
        }

        // X-Forwarded-For can contain multiple IPs, take the first one
        if (ip != null && ip.contains(",")) {
            ip = ip.split(",")[0].trim();
        }

        return ip != null ? ip : "unknown";
    }

    private boolean isBlankOrUnknown(String ip) {
        return ip == null || ip.isBlank() || "unknown".equalsIgnoreCase(ip);
    }
}
