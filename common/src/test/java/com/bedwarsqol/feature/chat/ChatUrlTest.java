package com.bedwarsqol.feature.chat;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The relay's base URL (PLAN "ChatUrl", Amendment 1): derived from the baked stats URL by renaming its first host
 * label, never from a custom stats URL; a {@code chatUrl} override only for loopback hosts; no baked URL means chat
 * is off. The WebSocket URL is {@code wss} except for loopback {@code http} (the smoke test).
 */
public class ChatUrlTest {

    private static final String BAKED = "https://bedwarsqol-stats.someone.workers.dev";

    @Test
    public void theBakedStatsHostGetsTheChatLabel() {
        assertEquals("https://cobblify-chat.someone.workers.dev", ChatUrl.base(BAKED, ""));
        assertEquals("https://cobblify-chat.someone.workers.dev", ChatUrl.base(BAKED + "/", null));
        assertEquals("https://cobblify-chat.someone.workers.dev", ChatUrl.base(BAKED + "/v1/stats?x=1", ""));
        assertEquals("https://cobblify-chat.example.com", ChatUrl.base("https://stats.example.com", ""));
        assertEquals("https://cobblify-chat.someone.workers.dev", ChatUrl.base(" HTTPS://Bedwarsqol-Stats.Someone.Workers.Dev ", ""));
    }

    @Test
    public void noUsableBakedUrlMeansChatIsOff() {
        assertEquals("", ChatUrl.base("", ""));
        assertEquals("", ChatUrl.base(null, null));
        assertEquals("not https", "", ChatUrl.base("http://bedwarsqol-stats.someone.workers.dev", ""));
        assertEquals("two labels would rename the domain", "", ChatUrl.base("https://example.com", ""));
        assertEquals("an IP", "", ChatUrl.base("https://10.0.0.1", ""));
        assertEquals("", ChatUrl.base("not a url", ""));
        assertEquals("credentials in the URL", "", ChatUrl.base("https://u:p@stats.example.com", ""));
    }

    @Test
    public void aLoopbackOverrideWins() {
        assertEquals("http://127.0.0.1:8787", ChatUrl.base(BAKED, "http://127.0.0.1:8787"));
        assertEquals("http://localhost:8787", ChatUrl.base(BAKED, "http://localhost:8787/"));
        assertEquals("http://[::1]:8787", ChatUrl.base(BAKED, "http://[::1]:8787"));
        assertEquals("works without a baked URL", "http://127.0.0.1:9", ChatUrl.base("", "http://127.0.0.1:9"));
    }

    @Test
    public void aNonLoopbackOverrideIsIgnored() {
        assertEquals("https://cobblify-chat.someone.workers.dev", ChatUrl.base(BAKED, "https://evil.example.com"));
        assertEquals("https://cobblify-chat.someone.workers.dev", ChatUrl.base(BAKED, "http://127.0.0.1.evil.com"));
        assertEquals("", ChatUrl.base("", "https://evil.example.com"));
        assertEquals("https://cobblify-chat.someone.workers.dev", ChatUrl.base(BAKED, "ftp://127.0.0.1"));
    }

    @Test
    public void theWebSocketUrl() {
        assertEquals("wss://cobblify-chat.someone.workers.dev/ws",
                ChatUrl.ws("https://cobblify-chat.someone.workers.dev"));
        assertEquals("ws://127.0.0.1:8787/ws", ChatUrl.ws("http://127.0.0.1:8787"));
        assertEquals("wss://localhost:8787/ws", ChatUrl.ws("https://localhost:8787"));
        assertNull("plain ws only for loopback", ChatUrl.ws("http://cobblify-chat.someone.workers.dev"));
        assertNull(ChatUrl.ws(""));
        assertNull(ChatUrl.ws(null));
    }

    @Test
    public void loopbackHosts() {
        assertTrue(ChatUrl.isLoopback("127.0.0.1"));
        assertTrue(ChatUrl.isLoopback("localhost"));
        assertTrue(ChatUrl.isLoopback("::1"));
        assertTrue(ChatUrl.isLoopback("[::1]"));
        assertFalse(ChatUrl.isLoopback("127.0.0.2"));
        assertFalse(ChatUrl.isLoopback("localhost.evil.com"));
        assertFalse(ChatUrl.isLoopback(null));
    }
}
