package com.bedwarsqol.feature.chat;

import com.bedwarsqol.stats.BackendDefaults;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Where the relay is (PLAN 2026-12-01 "ChatUrl", Amendment 1).
 * <ul>
 *   <li>From the stats URL baked into the jar ({@link BackendDefaults#url()}), never the player's custom stats URL:
 *       the first host label becomes {@code cobblify-chat} ({@code https://bedwarsqol-stats.X.workers.dev} gives
 *       {@code https://cobblify-chat.X.workers.dev}). Only {@code https}, a host name of three labels or more, no
 *       user info; path, query and port are dropped.</li>
 *   <li>A {@code chatUrl} override (from {@code cobblify.json}) wins only for a loopback host ({@code 127.0.0.1},
 *       {@code localhost}, {@code ::1}) over {@code http} or {@code https}, so a shared config cannot point auth
 *       elsewhere. Anything else is ignored.</li>
 *   <li>No usable URL gives "": chat is off.</li>
 * </ul>
 */
public final class ChatUrl {

    private static final String LABEL = "cobblify-chat";

    private ChatUrl() {}

    /** The base URL from the baked stats URL and the override, or "" (chat off). */
    public static String resolve(String override) {
        return base(BackendDefaults.url(), override);
    }

    /** The base URL (no trailing slash), or "". */
    public static String base(String bakedStatsUrl, String override) {
        String local = loopbackOverride(override);
        if (local != null) {
            return local;
        }
        return derived(bakedStatsUrl);
    }

    /**
     * The WebSocket URL for {@code base}: {@code wss://host[:port]/ws}, or {@code ws://} for a loopback {@code http}
     * base. Null for anything else (plain {@code ws} only on loopback).
     */
    public static String ws(String base) {
        URI u = uri(base);
        if (u == null || u.getHost() == null) {
            return null;
        }
        String scheme = u.getScheme().toLowerCase(Locale.ROOT);
        String rest = u.getHost().toLowerCase(Locale.ROOT) + (u.getPort() >= 0 ? ":" + u.getPort() : "");
        if (scheme.equals("https")) {
            return "wss://" + rest + "/ws";
        }
        if (scheme.equals("http") && isLoopback(u.getHost())) {
            return "ws://" + rest + "/ws";
        }
        return null;
    }

    /** {@code 127.0.0.1}, {@code localhost} or {@code ::1} (bracketed or not). */
    public static boolean isLoopback(String host) {
        if (host == null) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("127.0.0.1") || h.equals("localhost") || h.equals("::1") || h.equals("[::1]");
    }

    private static String loopbackOverride(String override) {
        URI u = uri(override);
        if (u == null || u.getHost() == null || u.getRawUserInfo() != null || !isLoopback(u.getHost())) {
            return null;
        }
        String scheme = u.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return null;
        }
        String host = u.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("::1")) {
            host = "[::1]";
        }
        return scheme + "://" + host + (u.getPort() >= 0 ? ":" + u.getPort() : "");
    }

    private static String derived(String baked) {
        URI u = uri(baked);
        if (u == null || u.getHost() == null || u.getRawUserInfo() != null
                || !"https".equalsIgnoreCase(u.getScheme())) {
            return "";
        }
        String host = u.getHost().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") || host.matches("[0-9.]+")) {
            return "";
        }
        String[] labels = host.split("\\.", -1);
        if (labels.length < 3) {
            return "";
        }
        for (String l : labels) {
            if (l.isEmpty()) {
                return "";
            }
        }
        return "https://" + LABEL + host.substring(labels[0].length());
    }

    private static URI uri(String s) {
        if (s == null || s.trim().isEmpty()) {
            return null;
        }
        try {
            URI u = new URI(s.trim());
            return u.getScheme() == null ? null : u;
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
