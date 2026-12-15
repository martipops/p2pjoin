package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class BoundedLinesTest {
    static BoundedLines of(String s, int max) {
        return new BoundedLines(new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)), max);
    }

    @Test
    void capsLongLinesAndKeepsTheNextOne() throws IOException {
        BoundedLines r = of("x".repeat(100_000) + "\nok\r\nlast", 16);
        BoundedLines.Line a = r.next();
        assertEquals(16, a.text().length());
        assertTrue(a.truncated());
        assertEquals(new BoundedLines.Line("ok", false), r.next());
        assertEquals(new BoundedLines.Line("last", false), r.next());
        assertNull(r.next());
    }

    @Test
    void passesOnReadErrors() {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("pipe broke");
            }
        };
        assertThrows(IOException.class, () -> new BoundedLines(broken, 10).next());
    }
}
