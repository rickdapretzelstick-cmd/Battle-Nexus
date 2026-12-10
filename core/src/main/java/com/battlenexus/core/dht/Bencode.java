package com.battlenexus.core.dht;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * BitTorrent's bencoding, as used by the DHT (BEP 3, BEP 5).
 *
 * Decoded values are {@link Long}, {@code byte[]}, {@code List<Object>} or {@code Map<String, Object>}
 * (keys read as ISO-8859-1, so every byte survives). For encoding, {@link String} values are also
 * accepted (written as UTF-8) and maps are written with sorted keys, as the format requires.
 */
public final class Bencode {
    private Bencode() {}

    public static final class BencodeException extends RuntimeException {
        BencodeException(String message) { super(message); }
    }

    // ---- encode ----

    public static byte[] encode(Object value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, value);
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, Object v) {
        if (v instanceof byte[] b) {
            writeAscii(out, b.length + ":");
            out.writeBytes(b);
        } else if (v instanceof String s) {
            write(out, s.getBytes(StandardCharsets.UTF_8));
        } else if (v instanceof Long || v instanceof Integer || v instanceof Short) {
            writeAscii(out, "i" + ((Number) v).longValue() + "e");
        } else if (v instanceof List<?> list) {
            out.write('l');
            for (Object o : list) write(out, o);
            out.write('e');
        } else if (v instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (var e : map.entrySet()) sorted.put((String) e.getKey(), e.getValue());
            out.write('d');
            for (var e : sorted.entrySet()) {
                write(out, e.getKey().getBytes(StandardCharsets.ISO_8859_1));
                write(out, e.getValue());
            }
            out.write('e');
        } else {
            throw new BencodeException("can't bencode " + (v == null ? "null" : v.getClass().getSimpleName()));
        }
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        out.writeBytes(s.getBytes(StandardCharsets.US_ASCII));
    }

    // ---- decode ----

    public static Object decode(byte[] data) {
        return decode(data, 0, data.length);
    }

    public static Object decode(byte[] data, int offset, int length) {
        Reader r = new Reader(data, offset, offset + length);
        Object v = r.read(0);
        if (r.pos != r.end) throw new BencodeException("trailing bytes after the value");
        return v;
    }

    private static final class Reader {
        final byte[] d;
        int pos;
        final int end;

        Reader(byte[] d, int pos, int end) {
            this.d = d;
            this.pos = pos;
            this.end = end;
        }

        Object read(int depth) {
            if (depth > 32) throw new BencodeException("nested too deeply");
            if (pos >= end) throw new BencodeException("unexpected end");
            byte c = d[pos];
            if (c == 'i') {
                pos++;
                int e = indexOf('e');
                String num = new String(d, pos, e - pos, StandardCharsets.US_ASCII);
                pos = e + 1;
                try {
                    return Long.parseLong(num);
                } catch (NumberFormatException ex) {
                    throw new BencodeException("bad integer '" + num + "'");
                }
            }
            if (c == 'l') {
                pos++;
                List<Object> list = new ArrayList<>();
                while (peek() != 'e') list.add(read(depth + 1));
                pos++;
                return list;
            }
            if (c == 'd') {
                pos++;
                Map<String, Object> map = new TreeMap<>();
                while (peek() != 'e') {
                    Object k = read(depth + 1);
                    if (!(k instanceof byte[] kb)) throw new BencodeException("dictionary key is not a string");
                    map.put(new String(kb, StandardCharsets.ISO_8859_1), read(depth + 1));
                }
                pos++;
                return map;
            }
            if (c >= '0' && c <= '9') {
                int colon = indexOf(':');
                int len;
                try {
                    len = Integer.parseInt(new String(d, pos, colon - pos, StandardCharsets.US_ASCII));
                } catch (NumberFormatException ex) {
                    throw new BencodeException("bad string length");
                }
                pos = colon + 1;
                if (len < 0 || pos + len > end) throw new BencodeException("string runs past the end");
                byte[] s = new byte[len];
                System.arraycopy(d, pos, s, 0, len);
                pos += len;
                return s;
            }
            throw new BencodeException("unexpected byte '" + (char) c + "'");
        }

        byte peek() {
            if (pos >= end) throw new BencodeException("unexpected end");
            return d[pos];
        }

        int indexOf(char ch) {
            for (int i = pos; i < end; i++) if (d[i] == ch) return i;
            throw new BencodeException("missing '" + ch + "'");
        }
    }

    // ---- helpers for reading decoded dictionaries ----

    public static byte[] bytes(Map<String, Object> m, String key) {
        return m.get(key) instanceof byte[] b ? b : null;
    }

    public static String string(Map<String, Object> m, String key) {
        byte[] b = bytes(m, key);
        return b == null ? null : new String(b, StandardCharsets.ISO_8859_1);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> dict(Map<String, Object> m, String key) {
        return m.get(key) instanceof Map<?, ?> d ? (Map<String, Object>) d : null;
    }
}
