package com.battlenexus.core.dht;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BencodeTest {

    private static String enc(Object o) {
        return new String(Bencode.encode(o), StandardCharsets.ISO_8859_1);
    }

    @Test
    void encodesTheBep5PingExactly() {
        // The example query from BEP 5.
        Map<String, Object> ping = Map.of("t", "aa", "y", "q", "q", "ping", "a", Map.of("id", "abcdefghij0123456789"));
        assertEquals("d1:ad2:id20:abcdefghij0123456789e1:q4:ping1:t2:aa1:y1:qe", enc(ping));
    }

    @Test
    void writesDictionaryKeysSorted() {
        assertEquals("d1:ai1e1:bi2e1:ci3ee", enc(Map.of("c", 3L, "a", 1L, "b", 2L)));
    }

    @Test
    void roundTripsEveryType() {
        byte[] binary = {0, (byte) 0xff, 'd', ':', 'e'};
        Object v = Bencode.decode(Bencode.encode(Map.of("n", -42L, "s", binary, "l", List.of(1L, "x", List.of()), "d", Map.of())));
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) v;
        assertEquals(-42L, m.get("n"));
        assertArrayEquals(binary, (byte[]) m.get("s"));
        List<?> l = (List<?>) m.get("l");
        assertEquals(1L, l.get(0));
        assertArrayEquals("x".getBytes(), (byte[]) l.get(1));
        assertEquals(List.of(), l.get(2));
        assertEquals(Map.of(), m.get("d"));
    }

    @Test
    void rejectsBrokenInput() {
        for (String bad : new String[] {"", "i12", "5:abc", "d1:ae", "l", "x", "i1ei2e", "d i1e1:ae", "-1:a"}) {
            assertThrows(Bencode.BencodeException.class, () -> Bencode.decode(bad.getBytes(StandardCharsets.ISO_8859_1)), bad);
        }
    }

    @Test
    void refusesToNestForever() {
        String deep = "l".repeat(100) + "e".repeat(100);
        assertThrows(Bencode.BencodeException.class, () -> Bencode.decode(deep.getBytes()));
    }
}
