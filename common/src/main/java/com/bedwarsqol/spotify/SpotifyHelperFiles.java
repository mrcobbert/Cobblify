package com.bedwarsqol.spotify;

import com.bedwarsqol.rewind.export.HelperStore;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The helper out of the mod jar (TASK A12). The jar holds its files under {@value #RESOURCE_DIR} and a list of their
 * SHA-256 digests ({@value #LIST}, as {@code shasum -a 256} writes it). Before <b>every</b> start each file's digest is
 * compared with the list; one that differs is written again. There is no setting, property or variable that names
 * another program.
 *
 * <p>macOS ties the player's permission to the program's place and bytes, so there it is always the same bundle at the
 * same path. On Windows the digest is in the file's name, so an update never has to replace a program that still runs.
 */
public final class SpotifyHelperFiles implements SpotifyHelper.Program {

    static final String RESOURCE_DIR = "/com/bedwarsqol/spotify/helper/";
    static final String LIST = "helper.sha256";
    private static final String WINDOWS_NAME = "cobblify-media.exe";
    private static final String WINDOWS_PREFIX = "cobblify-media-";
    private static final String MAC_BUNDLE = "Cobblify Music Helper.app";
    private static final String MAC_PROGRAM = MAC_BUNDLE + "/Contents/MacOS/cobblify-media";
    private static final Pattern LINE = Pattern.compile("[0-9a-f]{64}  [A-Za-z_][A-Za-z0-9_. -]*(/[A-Za-z_][A-Za-z0-9_. -]*)*");

    private final File folder;
    private final boolean windows;
    private final HelperStore.Resources resources;

    /** @param folder {@code ~/.cobblify/media} */
    public SpotifyHelperFiles(File folder, boolean windows, HelperStore.Resources resources) {
        this.folder = folder;
        this.windows = windows;
        this.resources = resources;
    }

    /** The mod jar. */
    public static HelperStore.Resources jar() {
        return name -> SpotifyHelperFiles.class.getResourceAsStream(RESOURCE_DIR + name);
    }

    /** A helper that was killed left its record of quiet: the old level is still owed. */
    public boolean owesALevel() {
        return new File(folder, "quiet").isFile();
    }

    @Override
    public List<String> command() throws IOException {
        Map<String, String> files = list();
        String program = windows ? WINDOWS_NAME : MAC_PROGRAM;
        if (!files.containsKey(program)) {
            return null;
        }
        File out = null;
        for (Map.Entry<String, String> e : files.entrySet()) {
            File f = place(e.getKey(), e.getValue());
            boolean isProgram = e.getKey().equals(program);
            if (!f.isFile() || !HelperStore.sha256(f).equals(e.getValue())) {
                unpack(e.getKey(), f, isProgram);
                if (!HelperStore.sha256(f).equals(e.getValue())) {
                    throw new IOException("the jar's helper does not match its list");
                }
            }
            if (isProgram) {
                out = f;
            }
        }
        if (windows) {
            deleteOlder(out);
        } else if (!out.canExecute() && !out.setExecutable(true, true)) {
            throw new IOException("not executable");
        }
        return Collections.singletonList(out.getAbsolutePath());
    }

    private File place(String name, String digest) {
        return new File(folder, windows && name.equals(WINDOWS_NAME)
                ? WINDOWS_PREFIX + digest.substring(0, 16) + ".exe" : name);
    }

    /** Path to digest; empty when the jar has no helper (a plain Gradle build). */
    private Map<String, String> list() throws IOException {
        Map<String, String> out = new LinkedHashMap<String, String>();
        InputStream in = resources.open(LIST);
        if (in == null) {
            return out;
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (!LINE.matcher(line).matches()) {
                    throw new IOException("bad list");
                }
                out.put(line.substring(66), line.substring(0, 64));
            }
        }
        return out;
    }

    /** Through a temporary file and a rename: a running copy keeps its old file. */
    private void unpack(String name, File target, boolean program) throws IOException {
        File dir = target.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("folder");
        }
        File temp = File.createTempFile("new-", ".tmp", folder);
        try (InputStream in = resources.open(name)) {
            if (in == null) {
                throw new IOException("missing in the jar");
            }
            Files.copy(in, temp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (program && !windows && !temp.setExecutable(true, true)) {
                throw new IOException("not executable");
            }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }

    /** One that still runs cannot be deleted; a later start does it. */
    private void deleteOlder(File keep) {
        File[] all = folder.listFiles();
        if (all == null) {
            return;
        }
        for (File f : all) {
            if (f.getName().startsWith(WINDOWS_PREFIX) && f.getName().endsWith(".exe") && !f.getName().equals(keep.getName())) {
                f.delete();
            }
        }
    }
}
