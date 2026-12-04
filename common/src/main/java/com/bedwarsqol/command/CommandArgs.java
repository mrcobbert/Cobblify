package com.bedwarsqol.command;

/**
 * Argument tidying for the client commands. Vanilla's command handler hands a command the raw line
 * split on a single space, so every doubled space in {@code /cobblify mode  solo} arrives as an empty
 * token and the subcommand reads it as its argument ("Unknown mode ''"). A line already split on
 * {@code \s+} has nothing here to tidy.
 */
public final class CommandArgs {

    private CommandArgs() {}

    /** {@code args} without its null or empty tokens, order kept. A null array yields an empty one. */
    public static String[] dropEmpty(String[] args) {
        if (args == null) return new String[0];
        int kept = 0;
        for (String a : args) {
            if (a != null && !a.isEmpty()) kept++;
        }
        String[] out = new String[kept];
        int i = 0;
        for (String a : args) {
            if (a != null && !a.isEmpty()) out[i++] = a;
        }
        return out;
    }
}
