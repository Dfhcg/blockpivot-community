package com.blockpivot.daemon.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConsoleRingBufferTest {
    @Test void boundsRetentionAndFiltersBySequence() {
        var buffer = new ConsoleRingBuffer(2, 128);
        buffer.append("stdout", "one");
        buffer.append("stderr", "two");
        buffer.append("stdout", "three");
        var lines = buffer.after(1, 2);
        assertEquals(2, lines.size());
        assertEquals("two", lines.get(0).text());
        assertEquals("three", lines.get(1).text());
    }

    @Test void rejectsNegativeSequenceAndInvalidLimit() {
        var buffer=new ConsoleRingBuffer(2,64);
        assertThrows(IllegalArgumentException.class,()->buffer.after(-1,1));
        assertThrows(IllegalArgumentException.class,()->buffer.after(0,0));
    }

    @Test void sanitizesControlCharactersAndBoundsLine() {
        var buffer = new ConsoleRingBuffer(2, 32);
        var line = buffer.append("stdout", "a\u0000b" + "x".repeat(100));
        assertFalse(line.text().contains("\u0000"));
        assertTrue(line.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 32);
    }
}
