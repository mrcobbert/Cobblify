package com.bedwarsqol.spotify;

import com.bedwarsqol.rewind.export.HelperStore;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** TASK A12: only the jar's own program is ever started, checked before every start. */
public class SpotifyHelperFilesTest {

    private static final String APP = "Cobblify Music Helper.app/Contents/";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final Map<String, byte[]> jar = new HashMap<String, byte[]>();
    private File folder;

    @Before
    public void folder() {
        folder = new File(tmp.getRoot(), "a b/media");
    }

    private void add(String name, String content) throws Exception {
        byte[] b = content.getBytes(StandardCharsets.UTF_8);
        jar.put(name, b);
        StringBuilder hex = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) {
            hex.append(String.format("%02x", x));
        }
        byte[] old = jar.get("helper.sha256");
        jar.put("helper.sha256", ((old == null ? "" : new String(old, StandardCharsets.UTF_8)) + hex + "  " + name + "\n")
                .getBytes(StandardCharsets.UTF_8));
    }

    private SpotifyHelperFiles files(boolean windows) {
        folder.mkdirs();
        HelperStore.Resources r = name -> jar.containsKey(name) ? new ByteArrayInputStream(jar.get(name)) : null;
        return new SpotifyHelperFiles(folder, windows, r);
    }

    private static String text(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void theMacBundleAtItsFixedPlace() throws Exception {
        add(APP + "Info.plist", "info");
        add(APP + "MacOS/cobblify-media", "program");
        add(APP + "_CodeSignature/CodeResources", "seal");
        File program = new File(files(false).command().get(0));
        assertEquals(new File(folder, APP + "MacOS/cobblify-media").getAbsoluteFile(), program);
        assertTrue(program.canExecute());
        assertEquals("seal", text(new File(folder, APP + "_CodeSignature/CodeResources")));

        long before = program.lastModified();
        assertTrue(program.setLastModified(before - 60_000));
        long old = program.lastModified();
        files(false).command();
        assertEquals("the same bytes are not written again", old, program.lastModified());

        for (String name : new String[]{"Info.plist", "MacOS/cobblify-media", "_CodeSignature/CodeResources"}) {
            File f = new File(folder, APP + name);
            Files.write(f.toPath(), "changed".getBytes(StandardCharsets.UTF_8));
            files(false).command();
            assertFalse(name, text(f).equals("changed"));
        }
        assertTrue(program.canExecute());
        for (File f : folder.listFiles()) {
            assertFalse(f.getName(), f.getName().endsWith(".tmp"));
        }
    }

    @Test
    public void theWindowsProgramByItsDigest() throws Exception {
        add("cobblify-media.exe", "one");
        SpotifyHelperFiles files = files(true);
        File first = new File(files.command().get(0));
        assertTrue(first.getName(), first.getName().matches("cobblify-media-[0-9a-f]{16}\\.exe"));
        Files.write(first.toPath(), "changed".getBytes(StandardCharsets.UTF_8));
        assertEquals(first, new File(files.command().get(0)));
        assertEquals("one", text(first));
        Files.write(new File(folder, "quiet").toPath(), new byte[1]);
        jar.clear();
        add("cobblify-media.exe", "two");
        File second = new File(files(true).command().get(0));
        assertEquals("two", text(second));
        assertFalse("the older one goes", first.exists());
        assertTrue("quiet's record stays", files.owesALevel());
    }

    @Test
    public void noHelperInTheJar() throws Exception {
        assertNull(files(true).command());
        add("cobblify-media.exe", "one");
        assertNull("the other system's", files(false).command());
        assertFalse(files(true).owesALevel());
    }

    @Test
    public void aJarThatDoesNotMatchItsListIsRefused() throws Exception {
        add("cobblify-media.exe", "one");
        jar.put("cobblify-media.exe", "other".getBytes(StandardCharsets.UTF_8));
        refused();
        jar.remove("cobblify-media.exe");
        refused();
        for (String line : new String[]{"../x", "/etc/x", "a/../b", "C:\\x", "a\\b", ""}) {
            jar.put("helper.sha256", (new String(new char[64]).replace('\0', '0') + "  " + line + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            refused();
        }
    }

    private void refused() {
        try {
            files(true).command();
            fail("started");
        } catch (IOException expected) {
            // no program
        }
    }
}
