package com.bedwarsqol.game;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * A small append-only text log at one file, for a diagnostic trail the user can send as one file. Each line is
 * prefixed with the time of day. The file is opened on the first line, not before (no file appears for a player who
 * never produces a line). A file found over {@link #CAP_BYTES} is replaced by a fresh one, a smaller one is appended
 * to, and after {@link #CAP_BYTES} written by this instance (one per process) a last "capped" line is written and
 * nothing more. Any I/O failure makes it silent for the rest of the process; it never throws. Thread-safe.
 *
 * <p>It shares no state with {@code DiagLog}, which stops writing for the whole process once {@code chat-diag.log}
 * passes its own cap.
 */
public final class BoundedLog {

    /** Size cap, both for the file found at open and for what one process writes. */
    public static final long CAP_BYTES = 512L * 1024L;

    private final File file;
    private final String header;
    private final long cap;
    private final SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss.SSS");

    private Writer out;
    private boolean done;
    private long written;

    /**
     * @param header written as the first line each time the file is opened, followed by the date; null for none
     */
    public BoundedLog(File file, String header) {
        this(file, header, CAP_BYTES);
    }

    BoundedLog(File file, String header, long capBytes) {
        this.file = file;
        this.header = header;
        this.cap = capBytes;
    }

    /** Appends one line (a newline inside it is written as is). Silent once capped or after a failure. */
    public synchronized void log(String line) {
        if (done) return;
        try {
            if (out == null) {
                open();
                if (header != null) write(header + " " + new SimpleDateFormat("yyyy-MM-dd").format(new Date()));
            }
            if (written >= cap) return;
            write(line);
            if (written >= cap) {
                write("... capped at " + cap + " bytes");
                done = true;
                close();
            }
        } catch (Throwable t) {
            done = true;
            close();
        }
    }

    private void open() throws Exception {
        File dir = file.getAbsoluteFile().getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("no folder " + dir);
        boolean append = file.length() <= cap;
        out = new OutputStreamWriter(new FileOutputStream(file, append), StandardCharsets.UTF_8);
    }

    private void write(String line) throws Exception {
        String s = time.format(new Date()) + " " + line + "\n";
        out.write(s);
        out.flush();
        written += s.getBytes(StandardCharsets.UTF_8).length;
    }

    private void close() {
        Writer w = out;
        out = null;
        if (w == null) return;
        try {
            w.close();
        } catch (Throwable ignored) {
            // silent
        }
    }
}
