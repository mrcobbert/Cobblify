package com.bedwarsqol.ornithe;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandResultStats;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.Entity;
import net.minecraft.util.BlockPos;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.IChatComponent;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Client commands are found and run whatever the case of their name (PLAN 2026-12-01 Amendments 13 and 22), so
 * {@code /CP hi} is ours and never reaches the server; anything that is not one of ours still is.
 */
public class ClientCommandsTest {

    /** Records what it ran. */
    static final class Recorder extends CommandBase {
        final String name;
        final List<String[]> runs = new ArrayList<String[]>();

        Recorder(String name) {
            this.name = name;
        }

        @Override
        public String getCommandName() {
            return name;
        }

        @Override
        public String getCommandUsage(ICommandSender sender) {
            return "/" + name;
        }

        @Override
        public List<String> getCommandAliases() {
            return Collections.singletonList(name + "alias");
        }

        @Override
        public boolean canCommandSenderUseCommand(ICommandSender sender) {
            return true;
        }

        @Override
        public void processCommand(ICommandSender sender, String[] args) {
            runs.add(args);
        }
    }

    /** A sender that keeps what it is told. */
    public static final class Sender implements ICommandSender {
        public final List<String> lines = new ArrayList<String>();

        @Override public String getName() { return "Tester"; }
        @Override public IChatComponent getDisplayName() { return new ChatComponentText("Tester"); }
        @Override public void addChatMessage(IChatComponent c) { lines.add(c.getUnformattedText()); }
        @Override public boolean canCommandSenderUseCommand(int level, String command) { return true; }
        @Override public BlockPos getPosition() { return BlockPos.ORIGIN; }
        @Override public Vec3 getPositionVector() { return new Vec3(0, 0, 0); }
        @Override public World getEntityWorld() { return null; }
        @Override public Entity getCommandSenderEntity() { return null; }
        @Override public boolean sendCommandFeedback() { return true; }
        @Override public void setCommandStat(CommandResultStats.Type type, int amount) { }
    }

    @Test
    public void aCommandIsFoundAndRunWhateverTheCaseOfItsName() {
        Recorder r = new Recorder("cctesta");
        ClientCommands.register(r);
        Sender s = new Sender();
        assertNotNull(ClientCommands.find("/CCTESTA hi"));
        assertNotNull(ClientCommands.find("/CcTestA"));
        assertNotNull(ClientCommands.find("/CCTESTAALIAS x"));
        assertTrue(ClientCommands.execute(s, "/CcTestA hi  there"));
        assertTrue(ClientCommands.execute(s, "/cctesta"));
        assertEquals(2, r.runs.size());
        assertEquals(Arrays.asList("hi", "", "there"), Arrays.asList(r.runs.get(0)));
        assertEquals(0, r.runs.get(1).length);
        assertEquals("no error line", Collections.<String>emptyList(), s.lines);
    }

    @Test
    public void otherInputIsNotOurs() {
        ClientCommands.register(new Recorder("cctestb"));
        Sender s = new Sender();
        assertNull(ClientCommands.find("cctestb hi"));
        assertNull(ClientCommands.find("/cctestbx hi"));
        assertNull(ClientCommands.find("/ cctestb"));
        assertFalse(ClientCommands.execute(s, "/somethingelse hi"));
        assertFalse(ClientCommands.execute(s, "plain chat"));
        assertFalse(ClientCommands.execute(null, "/cctestb"));
    }

    @Test
    public void aSpaceThatIsNotU0020AfterTheNameIsStillOurs() {
        // 1.8.9's chat box accepts U+00A0 (Option+Space on a Mac, pasted text) and other Unicode spaces, and draws
        // them like a space; String.trim keeps them (outcome review 2 O1).
        Recorder r = new Recorder("cctestc");
        ClientCommands.register(r);
        Sender s = new Sender();
        for (String sep : new String[]{"\u00a0", "\u3000", "\u2002", "\t"}) {
            assertNotNull(sep, ClientCommands.find("/cctestc" + sep + "hi"));
            assertNotNull(sep, ClientCommands.find("/CCTESTC" + sep + "hi"));
            assertNotNull(sep, ClientCommands.find("\u00a0/cctestc" + sep + "hi"));
            assertTrue(sep, ClientCommands.execute(s, "/cctestc" + sep + "hi there"));
        }
        assertEquals(4, r.runs.size());
        for (String[] args : r.runs) assertEquals(Arrays.asList("hi", "there"), Arrays.asList(args));
        assertTrue(ClientCommands.execute(s, "\u00a0/cctestc\u00a0"));
        assertEquals(0, r.runs.get(4).length);
        assertNull(ClientCommands.find("/\u00a0cctestc hi"));
        assertEquals("no error line", Collections.<String>emptyList(), s.lines);
    }
}
