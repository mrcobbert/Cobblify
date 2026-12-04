package com.bedwarsqol.gui.sheet;

/**
 * The live settings behind the sheet, by schema id, implemented over {@code ClientSettings}; the sheet lists only
 * the modules and rows it has. Toggles and choices save at once; numbers save on {@link #save()}, so a
 * slider drag writes the file once, when it ends.
 */
public interface SheetValues {

    /** Whether the sheet lists this module or row (or the footer's {@code SheetLayout.RESET_POSITIONS_ID}). */
    boolean has(String id);

    /** A module's on/off, or a toggle row's value. */
    boolean on(String id);

    void setOn(String id, boolean on);

    /** The chosen option name of an option row. */
    String choice(String id);

    void setChoice(String id, String option);

    /** A colour row's RGB. */
    default int color(String id) {
        return 0xFFFFFF;
    }

    /** Set a colour row; like a number it is written on {@link #save()}, so a drag writes the file once. */
    default void setColor(String id, int rgb) {
    }

    double number(String id);

    void setNumber(String id, double value);

    /** What a key row shows: the bound key's name, or "None". */
    String keyLabel(String id);

    /** Run an action row (Reset Session). */
    void run(String id);

    /** Write the settings file. */
    void save();
}
