package net.martipops.p2pjoin.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Reads lines of at most {@code max} bytes. A longer line is cut at {@code max} and the rest of it
 * skipped, so a misbehaving child process can't make us buffer without limit.
 */
public final class BoundedLines {
    public record Line(String text, boolean truncated) {}

    private final InputStream in;
    private final int max;

    public BoundedLines(InputStream in, int max) {
        this.in = in;
        this.max = max;
    }

    /** The next line, or null at end of stream. IOExceptions (a broken pipe) are passed on. */
    public Line next() throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(Math.min(max, 256));
        boolean truncated = false;
        int b;
        boolean any = false;
        while ((b = in.read()) != -1) {
            any = true;
            if (b == '\n') {
                break;
            }
            if (buf.size() < max) {
                buf.write(b);
            } else {
                truncated = true;
            }
        }
        if (!any) {
            return null;
        }
        String s = buf.toString(StandardCharsets.UTF_8);
        if (s.endsWith("\r")) {
            s = s.substring(0, s.length() - 1);
        }
        return new Line(s, truncated);
    }
}
