package com.battlenexus.core.relay;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * The Nexus relay: a TCP pipe for players whose host cannot be reached directly (NAT, no port forward).
 * Both sides connect <em>outwards</em> to the relay, so neither needs an open port.
 *
 * <pre>
 * host  → relay: "NEXUSRELAY1 HOST &lt;token&gt;\n"    waits idle;  relay → host:  "PAIRED\n" when a guest arrives
 * host  → relay: "READY\n" once it has connected the pipe to its world (a parked host that does not answer is dropped)
 * guest → relay: "NEXUSRELAY1 GUEST &lt;token&gt;\n"   relay → guest: "OK\n" (paired) or "NOHOST\n" / "DENIED\n"
 * </pre>
 * After READY/OK the relay copies bytes both ways untouched. The Minecraft connection inside is the normal
 * one (encrypted and Mojang-authenticated by the game itself); the relay never sees credentials.
 * The token is issued by the backend only to the two players of an accepted match.
 */
public final class RelayProtocol {
    public static final String MAGIC = "NEXUSRELAY1";
    public static final String PAIRED = "PAIRED";
    public static final String READY = "READY";
    public static final String OK = "OK";
    public static final String NO_HOST = "NOHOST";
    public static final String DENIED = "DENIED";
    public static final int MAX_LINE = 160;

    private RelayProtocol() {}

    /** Reads one '\n'-terminated ASCII line byte by byte, so nothing after it is consumed. */
    public static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        while (true) {
            int b = in.read();
            if (b < 0) throw new IOException("connection closed");
            if (b == '\n') return sb.toString();
            if (sb.length() >= MAX_LINE) throw new IOException("line too long");
            sb.append((char) b);
        }
    }

    public static void writeLine(OutputStream out, String line) throws IOException {
        out.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    /** Copies both ways until either side closes, then closes both. Blocks until done. */
    public static void pipe(Socket a, Socket b) {
        Thread t = Thread.ofVirtual().start(() -> copy(a, b));
        copy(b, a);
        try {
            t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void copy(Socket from, Socket to) {
        byte[] buf = new byte[16 * 1024];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
            // either side went away
        } finally {
            closeQuietly(from);
            closeQuietly(to);
        }
    }

    public static void closeQuietly(Socket s) {
        try {
            if (s != null) s.close();
        } catch (IOException ignored) {
        }
    }

    public static boolean validToken(String token) {
        return token != null && token.matches("[0-9a-f]{32}");
    }
}
