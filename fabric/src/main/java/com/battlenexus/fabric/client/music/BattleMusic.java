package com.battlenexus.fabric.client.music;

import com.battlenexus.fabric.client.cine.BattleScene;
import com.battlenexus.fabric.client.cine.CineSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Music during Nexus battles, on its own Battle Music slider (the game's own music is held off meanwhile).
 * A Note Block Studio song in {@code config/battle_nexus/battle_music/} plays if there is one (the first by
 * name, read fresh each battle); otherwise the bundled battle theme, if the jar has one. Fades out at the end.
 */
public final class BattleMusic {
    private BattleMusic() { }

    public static final ResourceLocation BUNDLED = ResourceLocation.fromNamespaceAndPath("battle_nexus", "music.battle");
    private static final ResourceLocation BUNDLED_FILE = ResourceLocation.fromNamespaceAndPath("battle_nexus", "sounds/music/battle.ogg");

    @SuppressWarnings("unchecked")
    private static final Holder<SoundEvent>[] INSTRUMENTS = new Holder[]{
            SoundEvents.NOTE_BLOCK_HARP, SoundEvents.NOTE_BLOCK_BASS, SoundEvents.NOTE_BLOCK_BASEDRUM, SoundEvents.NOTE_BLOCK_SNARE,
            SoundEvents.NOTE_BLOCK_HAT, SoundEvents.NOTE_BLOCK_GUITAR, SoundEvents.NOTE_BLOCK_FLUTE, SoundEvents.NOTE_BLOCK_BELL,
            SoundEvents.NOTE_BLOCK_CHIME, SoundEvents.NOTE_BLOCK_XYLOPHONE, SoundEvents.NOTE_BLOCK_IRON_XYLOPHONE,
            SoundEvents.NOTE_BLOCK_COW_BELL, SoundEvents.NOTE_BLOCK_DIDGERIDOO, SoundEvents.NOTE_BLOCK_BIT, SoundEvents.NOTE_BLOCK_BANJO,
            SoundEvents.NOTE_BLOCK_PLING};

    private static boolean playing;
    private static NbsSong song;
    private static long startNanos;
    private static int nextNote;
    private static double songOffset; // ticks already played before the current pass (looping)
    private static Track track;
    private static float fade = 1f; // note-block volume while fading out
    private static boolean fadingOut;
    private static long lastWanted;
    /** Its own volume (the Battle Music slider in Music & Sounds), played on Master so the Music slider doesn't touch it. */
    private static float volume() {
        return (float) Math.max(0, Math.min(1, CineSettings.get().battleMusicVolume));
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        // From the moment the stadium show starts (the construction too) through the battle; a short grace
        // covers the gap between the show handing off and the battle itself starting.
        boolean now = CineSettings.get().battleMusic
                && (BattleScene.inBattle() || com.battlenexus.fabric.client.stadium.StadiumClient.directing());
        if (now) lastWanted = System.nanoTime();
        boolean want = now || (playing && !fadingOut && System.nanoTime() - lastWanted < 4_000_000_000L);
        if (want && !playing) start(mc);
        if (!want && playing && !fadingOut) {
            fadingOut = true;
            if (track != null) track.fadeOut();
        }
        if (!playing) return;
        mc.getMusicManager().stopPlaying(); // the game's own music waits until we're done
        if (fadingOut) {
            fade -= 0.05f / 1.5f;
            if (fade <= 0 && (track == null || track.isStopped())) stop();
        }
        if (song != null && fade > 0) playNotes(mc);
    }

    private static void start(Minecraft mc) {
        playing = true;
        fadingOut = false;
        fade = 1f;
        song = userSong();
        if (song != null) {
            startNanos = System.nanoTime();
            nextNote = 0;
            songOffset = 0;
            return;
        }
        if (mc.getResourceManager().getResource(BUNDLED_FILE).isPresent()) {
            track = new Track();
            mc.getSoundManager().play(track);
        }
    }

    private static void stop() {
        playing = false;
        song = null;
        if (track != null) Minecraft.getInstance().getSoundManager().stop(track);
        track = null;
    }

    /** Leaving the world: no music hangs on. */
    public static void reset() {
        if (playing) stop();
    }

    private static NbsSong userSong() {
        Path dir = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("battle_nexus").resolve("battle_music");
        try {
            Files.createDirectories(dir);
            List<Path> files;
            try (Stream<Path> s = Files.list(dir)) {
                files = s.filter(p -> p.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".nbs"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
            }
            for (Path f : files) {
                try {
                    NbsSong n = NbsSong.read(f);
                    if (!n.notes.isEmpty()) return n;
                } catch (Exception e) {
                    org.slf4j.LoggerFactory.getLogger("battle_nexus").warn("Battle music {} can't be read: {}", f.getFileName(), e.toString());
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static void playNotes(Minecraft mc) {
        double now = (System.nanoTime() - startNanos) / 1e9 * song.ticksPerSecond - songOffset;
        List<NbsSong.Note> ns = song.notes;
        int played = 0;
        while (nextNote < ns.size() && ns.get(nextNote).tick() <= now) {
            NbsSong.Note n = ns.get(nextNote++);
            // A burst after a hitch plays only the last moment, not a pile-up.
            if (now - n.tick() > 3) continue;
            if (++played > 24) continue;
            float vol = n.volume() * fade * volume() * 0.75f;
            mc.getSoundManager().play(new SimpleSoundInstance(INSTRUMENTS[n.instrument()].value().getLocation(), SoundSource.MASTER, vol,
                    pitch(n.key()), RandomSource.create(), false, 0, SoundInstance.Attenuation.NONE, 0, 0, 0, true));
        }
        if (now >= song.length) {
            // Loop from the song's loop point (or the start).
            int from = song.loop ? song.loopStart : 0;
            songOffset += song.length - from;
            nextNote = 0;
            while (nextNote < ns.size() && ns.get(nextNote).tick() < from) nextNote++;
        }
    }

    /** Note-block pitch for a key (45 = 1.0); keys outside the two playable octaves fold in by octaves. */
    private static float pitch(double key) {
        double p = Math.pow(2, (key - 45) / 12.0);
        while (p > 2.0) p /= 2;
        while (p < 0.5) p *= 2;
        return (float) p;
    }

    /** The bundled theme, looping, faded out at the end. */
    private static final class Track extends AbstractTickableSoundInstance {
        private boolean fading;

        Track() {
            super(SoundEvent.createVariableRangeEvent(BUNDLED), SoundSource.MASTER, RandomSource.create());
            this.looping = true;
            this.delay = 0;
            this.volume = volume();
            this.relative = true;
            this.attenuation = SoundInstance.Attenuation.NONE;
        }

        void fadeOut() {
            fading = true;
        }

        @Override
        public void tick() {
            if (fading) {
                level -= 0.05f / 1.5f;
                if (level <= 0) {
                    level = 0;
                    stop();
                }
            }
            volume = Math.max(0.0001f, volume() * level); // follows the slider live
        }

        private float level = 1f;
    }
}
