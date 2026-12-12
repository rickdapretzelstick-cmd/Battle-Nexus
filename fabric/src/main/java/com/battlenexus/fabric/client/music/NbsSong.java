package com.battlenexus.fabric.client.music;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A Note Block Studio song (.nbs, the classic format and versions 1-5), read into a flat list of notes.
 * Only the 16 vanilla instruments are kept; notes on custom instruments are skipped.
 */
public final class NbsSong {
    /** One note: when (in song ticks), which vanilla instrument (0-15), the key (45 = F#4, the note block's middle) plus cents, and volume. */
    public record Note(int tick, int instrument, double key, float volume) { }

    public final String title;
    public final double ticksPerSecond;
    public final int length; // in ticks
    public final boolean loop;
    public final int loopStart;
    public final List<Note> notes;

    private NbsSong(String title, double tps, int length, boolean loop, int loopStart, List<Note> notes) {
        this.title = title;
        this.ticksPerSecond = tps;
        this.length = length;
        this.loop = loop;
        this.loopStart = loopStart;
        this.notes = notes;
    }

    public static NbsSong read(Path file) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN);
        int first = b.getShort() & 0xFFFF;
        int version = 0, vanilla = 10, length;
        if (first == 0) {
            version = b.get() & 0xFF;
            vanilla = b.get() & 0xFF;
            length = version >= 3 ? b.getShort() & 0xFFFF : 0;
        } else {
            length = first;
        }
        int layers = b.getShort() & 0xFFFF;
        String title = str(b);
        str(b); // author
        str(b); // original author
        str(b); // description
        double tps = Math.max(1, (b.getShort() & 0xFFFF) / 100.0);
        b.get(); // auto-save
        b.get(); // auto-save minutes
        b.get(); // time signature
        b.getInt(); // minutes spent
        b.getInt(); // left clicks
        b.getInt(); // right clicks
        b.getInt(); // blocks added
        b.getInt(); // blocks removed
        str(b); // imported from
        boolean loop = false;
        int loopStart = 0;
        if (version >= 4) {
            loop = b.get() != 0;
            b.get(); // max loop count
            loopStart = b.getShort() & 0xFFFF;
        }
        // Notes: jumps in ticks, then jumps in layers within each tick.
        record Raw(int tick, int layer, int inst, int key, int vel, int pitch) { }
        List<Raw> raw = new ArrayList<>();
        int tick = -1, last = 0;
        while (true) {
            int jt = b.getShort() & 0xFFFF;
            if (jt == 0) break;
            tick += jt;
            int layer = -1;
            while (true) {
                int jl = b.getShort() & 0xFFFF;
                if (jl == 0) break;
                layer += jl;
                int inst = b.get() & 0xFF, key = b.get() & 0xFF, vel = 100, pitch = 0;
                if (version >= 4) {
                    vel = b.get() & 0xFF;
                    b.get(); // panning
                    pitch = b.getShort();
                }
                raw.add(new Raw(tick, layer, inst, key, vel, pitch));
                last = tick;
            }
        }
        // Layer volumes (the section may be missing in hand-made files).
        int[] layerVol = new int[Math.max(layers, 1)];
        java.util.Arrays.fill(layerVol, 100);
        try {
            for (int i = 0; i < layers; i++) {
                str(b);
                if (version >= 4) b.get(); // lock
                layerVol[i] = b.get() & 0xFF;
                if (version >= 2) b.get(); // stereo
            }
        } catch (RuntimeException ignored) {
        }
        List<Note> notes = new ArrayList<>();
        for (Raw r : raw) {
            if (r.inst >= Math.min(vanilla, 16)) continue;
            float vol = (r.layer < layerVol.length ? layerVol[r.layer] : 100) / 100f * r.vel / 100f;
            if (vol <= 0.01f) continue;
            notes.add(new Note(r.tick, r.inst, r.key + r.pitch / 100.0, vol));
        }
        if (length <= 0) length = last + 1;
        return new NbsSong(title, tps, Math.max(length, last + 1), loop, loopStart, notes);
    }

    private static String str(ByteBuffer b) {
        int n = b.getInt();
        if (n < 0 || n > b.remaining()) throw new IllegalStateException("bad string");
        byte[] a = new byte[n];
        b.get(a);
        return new String(a, StandardCharsets.UTF_8);
    }
}
