package com.bedwarsqol.feature.chat;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The wire fixture the relay Worker ships ({@code server/chat-worker/test/fixtures/frames.json}), shared by the node
 * tests and these Java tests (PLAN 2026-12-01 Amendment 21). Found by walking up from Gradle's working directory:
 * {@code ornithe/} and {@code lunar/} are one level below the repo root ({@code ../server/...}), the Forge build runs
 * in {@code versions/1.8.9-forge/}, two levels below.
 */
public final class ChatFixture {

    private static final String PATH = "server/chat-worker/test/fixtures/frames.json";
    private static final int MAX_UP = 4;

    private static JsonObject root;

    private ChatFixture() {}

    public static synchronized JsonObject root() {
        if (root != null) {
            return root;
        }
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        for (int up = 0; up <= MAX_UP && dir != null; up++, dir = dir.getParentFile()) {
            File f = new File(dir, PATH);
            if (f.isFile()) {
                try {
                    String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                    root = new JsonParser().parse(text).getAsJsonObject();
                    return root;
                } catch (IOException e) {
                    throw new AssertionError("cannot read " + f.getAbsolutePath(), e);
                }
            }
        }
        throw new AssertionError("frames.json not found from " + new File(".").getAbsolutePath());
    }

    /** A file under the repo root (found the same way as the fixture), e.g. {@code server/chat-worker/src/x.js}. */
    public static File repoFile(String path) {
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        for (int up = 0; up <= MAX_UP && dir != null; up++, dir = dir.getParentFile()) {
            File f = new File(dir, path);
            if (f.isFile()) {
                return f;
            }
        }
        throw new AssertionError(path + " not found from " + new File(".").getAbsolutePath());
    }

    public static JsonObject object(String key) {
        return root().getAsJsonObject(key);
    }

    /** Parses a JSON string (encoder output) for comparison with fixture elements. */
    public static JsonElement json(String text) {
        return new JsonParser().parse(text);
    }
}
