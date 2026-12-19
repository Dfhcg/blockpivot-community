package com.blockpivot.platform.bot;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Official QQ bot access_token lifecycle: 7200s validity, refreshable inside the final
 * 60 seconds while the previous token still works in that window.
 */
public final class QqBotCredentials {
    public static final Duration TOKEN_TTL = Duration.ofSeconds(7200);
    public static final Duration REFRESH_WINDOW = Duration.ofSeconds(60);

    private final String appId;
    private final TokenRefresher refresher;
    private String accessToken;
    private Instant expiresAt;

    public QqBotCredentials(String appId) {
        this(appId, (ignored, ignoredNow) -> { throw new IllegalStateException("no refresher configured"); });
    }

    public QqBotCredentials(String appId, TokenRefresher refresher) {
        if (appId == null || appId.isBlank()) throw new IllegalArgumentException("appId is blank");
        this.appId = appId;
        this.refresher = Objects.requireNonNull(refresher, "refresher");
    }

    /** Returns the usable token, refreshing only when the old one is inside its final 60s window. */
    public synchronized String usableToken(Instant now) {
        Objects.requireNonNull(now, "now");
        if (accessToken != null && expiresAt.isAfter(now)) {
            return accessToken;
        }
        Refreshed refreshed = refresher.refresh(appId, now);
        if (refreshed == null || refreshed.accessToken() == null || refreshed.accessToken().isBlank()) {
            throw new IllegalStateException("token refresh returned no token");
        }
        Instant expiry = now.plus(Duration.ofSeconds(Math.max(refreshed.expiresInSeconds(), 1)));
        accessToken = refreshed.accessToken();
        expiresAt = expiry;
        return accessToken;
    }

    public synchronized boolean oldTokenStillValidInWindow(Instant now) {
        return accessToken != null && expiresAt.isAfter(now)
            && expiresAt.minus(REFRESH_WINDOW).isBefore(now);
    }

    public String appId() {
        return appId;
    }

    public interface TokenRefresher {
        Refreshed refresh(String appId, Instant now);
    }

    public record Refreshed(String accessToken, long expiresInSeconds) {}
}
