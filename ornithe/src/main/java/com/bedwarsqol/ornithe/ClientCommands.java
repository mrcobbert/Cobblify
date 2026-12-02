package com.bedwarsqol.ornithe;

import net.minecraft.command.CommandHandler;
import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Client-side commands for the Ornithe build, which has no Forge {@code ClientCommandHandler} and no
 * OSL commands module. A vanilla {@link CommandHandler} holds the commands, so execution, usage and
 * error messages are vanilla's (as they were through Forge's handler). Two mixins feed it:
 * {@code GuiScreenCommandMixin} (chat submit) and {@code GuiChatCompletionMixin} (tab completion).
 *
 * <p>Unlike Forge's handler, only input starting with {@code /} is treated as a command, so a plain
 * chat line that happens to equal a command name is still sent as chat.
 *
 * <p>Command names match in any case (PLAN 2026-12-01 Amendments 13 and 22): {@code /CP hi} is our {@code /cp}, so
 * a Cobblify Chat line typed with caps lock never reaches the server. Every registered name and alias is lowercase.
 *
 * <p>Tab completion of a line of ours stays on the client too ({@link #staysLocal}, {@code ClientCompletion}): vanilla
 * would send the text left of the cursor to the server as a tab-complete request (code review 2 I1).
 */
public final class ClientCommands {

    private static final CommandHandler HANDLER = new CommandHandler();

    private ClientCommands() {
    }

    public static void register(ICommand command) {
        HANDLER.registerCommand(command);
    }

    /** The registered command named by {@code message} ({@code /name args...}), or null. */
    static ICommand find(String message) {
        if (message == null) return null;
        String trimmed = message.trim();
        if (!trimmed.startsWith("/")) return null;
        return HANDLER.getCommands().get(name(trimmed).toLowerCase(Locale.ROOT));
    }

    /** The command name of a trimmed {@code /name args...} line, as typed. */
    private static String name(String trimmed) {
        return trimmed.substring(1).split(" ")[0];
    }

    /**
     * Runs {@code message} if it names one of our commands.
     *
     * @return true when the message was ours (run or answered with an error) and must not reach the
     *         server
     */
    public static boolean execute(ICommandSender sender, String message) {
        if (sender == null || find(message) == null) return false;
        // The vanilla handler looks names up as typed: hand it the lowercase name, the rest unchanged.
        String trimmed = message.trim();
        String name = name(trimmed);
        HANDLER.executeCommand(sender, "/" + name.toLowerCase(Locale.ROOT) + trimmed.substring(1 + name.length()));
        return true;
    }

    /**
     * True when Tab in {@code leftOfCursor} must not reach the server: one of our commands with text after its name
     * ({@code /cp rush blue, Ste}, {@code /cobblify statstoken ...}). The line would never go to the server on Enter,
     * so its text must not go on Tab either. A bare command name being completed ({@code /c}, {@code /cp}) still goes,
     * so server commands keep completing.
     */
    public static boolean staysLocal(String leftOfCursor) {
        return staysLocal(leftOfCursor, HANDLER.getCommands().keySet());
    }

    /**
     * {@link #staysLocal(String)} for the command names (and aliases, lowercase) in {@code names}: leading whitespace
     * skipped, then {@code /}, a name in any case, and a space. The name is read as {@link #find} reads it.
     */
    static boolean staysLocal(String leftOfCursor, Set<String> names) {
        if (leftOfCursor == null || names == null) return false;
        int start = 0;
        while (start < leftOfCursor.length() && leftOfCursor.charAt(start) <= ' ') start++;
        if (!leftOfCursor.startsWith("/", start)) return false;
        int space = leftOfCursor.indexOf(' ', start + 1);
        if (space < 0) return false;
        return names.contains(leftOfCursor.substring(start + 1, space).toLowerCase(Locale.ROOT));
    }

    /**
     * Completions for {@code leftOfCursor} (which starts with {@code /}): command names while the
     * first word is typed, else the matching command's own completions. Empty when nothing matches.
     */
    public static List<String> complete(ICommandSender sender, String leftOfCursor, BlockPos pos) {
        if (sender == null || leftOfCursor == null || !leftOfCursor.startsWith("/")) return Collections.emptyList();
        String input = leftOfCursor.substring(1);
        if (input.indexOf(' ') >= 0 && find(leftOfCursor) == null) return Collections.emptyList();
        List<String> options = HANDLER.getTabCompletionOptions(sender, input, pos);
        if (options == null || options.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>(options);
        if (input.indexOf(' ') < 0) {
            // Command names complete with their slash, as Forge's handler offered them.
            for (int i = 0; i < out.size(); i++) out.set(i, "/" + out.get(i));
        }
        return out;
    }
}
