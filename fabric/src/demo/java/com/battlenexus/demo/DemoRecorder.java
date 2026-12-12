package com.battlenexus.demo;

import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.provenance.AcquisitionMethod;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.practice.PracticeService;
import com.battlenexus.fabric.provenance.ProvenanceStore;
import com.battlenexus.fabric.registration.RegistrationService;
import com.battlenexus.fabric.registration.TeamBook;
import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.api.moves.Moves;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.battles.DefaultActionResponse;
import com.cobblemon.mod.common.battles.InBattleMove;
import com.cobblemon.mod.common.battles.MoveActionResponse;
import com.cobblemon.mod.common.battles.ShowdownActionRequest;
import com.cobblemon.mod.common.battles.actor.PlayerBattleActor;
import com.cobblemon.mod.common.client.CobblemonClient;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Dev only: makes a throwaway world, registers a caught team, starts a practice battle against an AI leader,
 * plays it (a short pause on each choice, like a player deciding) and films it frame by frame from the game's
 * own picture into ffmpeg, in real time at 30 fps. Quits the game when the battle is over.
 */
public final class DemoRecorder implements ClientModInitializer {
    private static final int FPS = 30;
    private static final String TRAINER = System.getProperty("nexus.demo.trainer", "leader_cinder");
    private static final long MAX_MS = 9 * 60_000;

    private enum State { TITLE, LOADING, SETTLING, PLAYING, ENDING, DONE }

    private static State state = State.TITLE;
    private static int wait;
    private static boolean sawBattle;

    // ---- capture ----
    private static volatile boolean recording;
    private static Process ffmpeg;
    private static Thread writer;
    private static final BlockingQueue<Object[]> FRAMES = new ArrayBlockingQueue<>(6);
    private static final Object STOP = new Object();
    private static ByteBuffer pixels;
    private static int fw, fh;
    private static long startNs, written;

    @Override
    public void onInitializeClient() {
        BattleNexusMod.LOG.info("[Battle Nexus demo] recorder loaded; trainer {}", TRAINER);
        ClientTickEvents.END_CLIENT_TICK.register(DemoRecorder::tick);
    }

    private static void tick(Minecraft mc) {
        if (wait > 0) { wait--; return; }
        switch (state) {
            case TITLE -> {
                mc.options.pauseOnLostFocus = false;
                mc.options.tutorialStep = TutorialSteps.NONE;
                mc.options.onboardAccessibility = false;
                mc.options.renderDistance().set(6);
                if (mc.screen instanceof AccessibilityOnboardingScreen) {
                    mc.options.save();
                    mc.setScreen(new TitleScreen());
                    wait = 20;
                    return;
                }
                if (!(mc.screen instanceof TitleScreen)) return;
                mc.options.save();
                createWorld(mc);
                state = State.LOADING;
            }
            case LOADING -> {
                if (mc.player != null && mc.level != null && mc.getSingleplayerServer() != null && mc.screen == null) {
                    state = State.SETTLING;
                    wait = 80; // chunks and models settle
                }
            }
            case SETTLING -> {
                MinecraftServer server = mc.getSingleplayerServer();
                UUID me = mc.player.getUUID();
                startRecording(mc);
                server.execute(() -> setUpAndStart(server, me));
                state = State.PLAYING;
            }
            case PLAYING -> {
                boolean inBattle = CobblemonClient.INSTANCE.getBattle() != null;
                sawBattle |= inBattle;
                boolean tooLong = System.nanoTime() - startNs > MAX_MS * 1_000_000L;
                if ((sawBattle && !inBattle) || tooLong) {
                    if (tooLong) BattleNexusMod.LOG.warn("[Battle Nexus demo] stopping: took over {} ms", MAX_MS);
                    state = State.ENDING;
                    wait = 120; // the walk home after the battle
                }
            }
            case ENDING -> {
                stopRecording();
                state = State.DONE;
                mc.stop();
            }
            case DONE -> { }
        }
    }

    private static void createWorld(Minecraft mc) {
        GameRules rules = new GameRules();
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        LevelSettings settings = new LevelSettings("Battle Nexus demo " + System.currentTimeMillis(), GameType.CREATIVE, false,
                Difficulty.PEACEFUL, true, rules, WorldDataConfiguration.DEFAULT);
        mc.createWorldOpenFlows().createFreshLevel(settings.levelName(), settings, new WorldOptions(20261212L, false, false),
                ra -> ra.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                mc.screen);
    }

    // ---- server side: a caught, registered team, then practice ----

    private static final String[][] TEAM = {
            {"garchomp level=50", "earthquake", "dragonclaw", "stoneedge", "swordsdance"},
            {"lucario level=50", "aurasphere", "flashcannon", "extremespeed", "nastyplot"},
            {"gyarados level=50", "waterfall", "icefang", "bounce", "dragondance"},
            {"gengar level=50", "shadowball", "sludgebomb", "thunderbolt", "focusblast"},
    };

    private static void setUpAndStart(MinecraftServer server, UUID me) {
        ServerPlayer p = server.getPlayerList().getPlayer(me);
        if (p == null) { BattleNexusMod.LOG.error("[Battle Nexus demo] no player"); return; }
        var data = Cobblemon.INSTANCE.getPlayerDataManager().getGenericData(p);
        data.setStarterPrompted(true);
        data.setStarterSelected(true);
        var party = PlayerExtensionsKt.party(p);
        party.clearParty();
        List<String> keys = new ArrayList<>();
        for (String[] row : TEAM) {
            Pokemon mon = PokemonProperties.Companion.parse(row[0]).create();
            mon.getMoveSet().clear();
            for (int i = 1; i < row.length; i++) mon.getMoveSet().setMove(i - 1, Moves.INSTANCE.getByName(row[i]).create());
            // Caught by this player, as the provenance tracker writes it in play.
            ProvenanceStore.write(mon, ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE,
                    mon.getUuid(), p.getUUID(), "sp:demo", 1, mon.getSpecies().getResourceIdentifier().toString(), mon.getLevel(),
                    "ball=cobblemon:ultra_ball"));
            party.add(mon);
            RegistrationService.Result r = NexusServices.registration().register(server, p.getUUID(), mon);
            if (r instanceof RegistrationService.Accepted ok) keys.add(ok.registration().key());
            else BattleNexusMod.LOG.error("[Battle Nexus demo] registration refused: {}", r);
        }
        TeamBook.setTeam(p.getUUID(), 0, keys);
        TeamBook.setActive(p.getUUID(), 0);
        if (!keys.isEmpty()) TeamBook.setPartner(p.getUUID(), keys.get(0));
        String why = PracticeService.start(p, TRAINER, MatchRules.GameType.SINGLES, MatchRules.LevelRule.LEVEL_50);
        if (why != null) {
            BattleNexusMod.LOG.error("[Battle Nexus demo] practice refused: {}", why);
            Minecraft.getInstance().execute(() -> { state = State.ENDING; wait = 0; });
            return;
        }
        play(server, me, null, 0, new Random(7));
    }

    /** Answers each choice after a short think, as a player would: mostly the strongest-looking move. */
    private static void play(MinecraftServer server, UUID me, ShowdownActionRequest seen, int seenFor, Random rnd) {
        server.execute(() -> {
            PracticeService.Session s = PracticeService.sessionOf(me);
            if (s == null) return; // the battle is over and they've gone home
            if (s.battle() != null && s.battle().getEnded()) return;
            ShowdownActionRequest req = null;
            PlayerBattleActor actor = null;
            if (s.battle() != null) {
                for (var a : s.battle().getActors()) {
                    if (a instanceof PlayerBattleActor pa && pa.getMustChoose() && pa.getRequest() != null && pa.getResponses().isEmpty()) {
                        actor = pa;
                        req = pa.getRequest();
                    }
                }
            }
            int age = req != null && req == seen ? seenFor + 1 : 0;
            if (actor != null && age >= 9) { // about 2 s to "decide"
                boolean forced = req.getForceSwitch() != null && req.getForceSwitch().contains(Boolean.TRUE);
                if (forced) {
                    // Send in the next healthy Pokémon on the bench, as a player would pick it in the Switch menu.
                    java.util.Set<UUID> out = new java.util.HashSet<>();
                    for (var ab : actor.getActivePokemon()) if (ab.getBattlePokemon() != null) out.add(ab.getBattlePokemon().getUuid());
                    UUID next = null;
                    for (var bp : actor.getPokemonList()) {
                        if (bp.getHealth() > 0 && !out.contains(bp.getUuid())) { next = bp.getUuid(); break; }
                    }
                    try {
                        actor.setActionResponses(List.of(next != null ? new com.cobblemon.mod.common.battles.SwitchActionResponse(next) : new DefaultActionResponse()));
                    } catch (RuntimeException refused) {
                        BattleNexusMod.LOG.warn("[Battle Nexus demo] switch refused: {}", refused.getMessage());
                        actor.setActionResponses(List.of(new DefaultActionResponse()));
                    }
                } else if (req.getActive() == null || req.getActive().isEmpty() || actor.getActivePokemon().isEmpty()) {
                    actor.setActionResponses(List.of(new DefaultActionResponse()));
                } else {
                    List<InBattleMove> usable = new ArrayList<>();
                    for (InBattleMove m : req.getActive().get(0).getMoves()) if (m.canBeUsed()) usable.add(m);
                    if (usable.isEmpty()) actor.setActionResponses(List.of(new DefaultActionResponse()));
                    else {
                        // Attack most turns; the first three moves of each set are its attacks.
                        int pick = rnd.nextInt(10) < 8 ? rnd.nextInt(Math.min(3, usable.size())) : rnd.nextInt(usable.size());
                        InBattleMove move = usable.get(pick);
                        // Single-target moves need a target: the opponent's active Pokémon, as the battle UI sends it.
                        String target = null;
                        var active = actor.getActivePokemon().isEmpty() ? null : actor.getActivePokemon().get(0);
                        var targets = active == null ? null : move.getTargets(active);
                        if (targets != null) {
                            for (var t : targets) if (!t.isAllied(active)) { target = t.getPNX(); break; }
                            if (target == null && !targets.isEmpty()) target = targets.get(0).getPNX();
                        }
                        try {
                            actor.setActionResponses(List.of(new MoveActionResponse(move.getId(), target, null)));
                        } catch (RuntimeException refused) {
                            BattleNexusMod.LOG.warn("[Battle Nexus demo] {} refused ({}): letting the battle choose", move.getId(), refused.getMessage());
                            actor.setActionResponses(List.of(new DefaultActionResponse()));
                        }
                    }
                }
                later(server, () -> play(server, me, null, 0, rnd));
                return;
            }
            ShowdownActionRequest r = req;
            later(server, () -> play(server, me, r, age, rnd));
        });
    }

    private static void later(MinecraftServer server, Runnable r) {
        com.battlenexus.fabric.util.ServerScheduler.later(5, srv -> r.run());
    }

    // ---- capture: the main render target, read each frame, piped to ffmpeg at a steady 30 fps ----

    private static void startRecording(Minecraft mc) {
        RenderTarget rt = mc.getMainRenderTarget();
        fw = rt.width;
        fh = rt.height;
        pixels = BufferUtils.createByteBuffer(fw * fh * 4);
        String out = System.getProperty("nexus.demo.out");
        new File(out).getParentFile().mkdirs();
        List<String> cmd = List.of(System.getProperty("nexus.demo.ffmpeg"), "-y", "-loglevel", "error",
                "-f", "rawvideo", "-pix_fmt", "rgba", "-s", fw + "x" + fh, "-r", String.valueOf(FPS), "-i", "-",
                "-vf", "vflip,scale=1920:1080:force_original_aspect_ratio=decrease,pad=1920:1080:(ow-iw)/2:(oh-ih)/2",
                "-c:v", "libx264", "-preset", "ultrafast", "-crf", "16", "-pix_fmt", "yuv420p", out);
        try {
            ffmpeg = new ProcessBuilder(cmd).redirectErrorStream(true)
                    .redirectOutput(new File(new File(out).getParentFile(), "ffmpeg.log")).start();
        } catch (Exception e) {
            BattleNexusMod.LOG.error("[Battle Nexus demo] could not start ffmpeg", e);
            return;
        }
        OutputStream os = new BufferedOutputStream(ffmpeg.getOutputStream(), 1 << 22);
        writer = new Thread(() -> {
            try {
                while (true) {
                    Object[] f = FRAMES.take();
                    if (f[0] == STOP) break;
                    byte[] b = (byte[]) f[0];
                    for (int i = 0, n = (Integer) f[1]; i < n; i++) os.write(b);
                }
                os.close();
            } catch (Exception e) {
                BattleNexusMod.LOG.error("[Battle Nexus demo] writing frames failed", e);
            }
        }, "battle-nexus-demo-writer");
        writer.setDaemon(true);
        writer.start();
        startNs = System.nanoTime();
        written = 0;
        recording = true;
        BattleNexusMod.LOG.info("[Battle Nexus demo] recording {}x{} to {}", fw, fh, out);
    }

    /** Render thread, after each frame is drawn. */
    public static void onFrame() {
        if (!recording) return;
        long due = (System.nanoTime() - startNs) * FPS / 1_000_000_000L + 1;
        int n = (int) (due - written);
        if (n <= 0) return;
        RenderTarget rt = Minecraft.getInstance().getMainRenderTarget();
        if (rt.width != fw || rt.height != fh) return; // resized: hold the last frame
        int prev = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, rt.frameBufferId);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        pixels.clear();
        GL11.glReadPixels(0, 0, fw, fh, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prev);
        byte[] b = new byte[fw * fh * 4];
        pixels.get(b);
        try {
            FRAMES.put(new Object[]{b, n});
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        written += n;
    }

    private static void stopRecording() {
        if (!recording) return;
        recording = false;
        try {
            FRAMES.put(new Object[]{STOP, 0});
            writer.join(30_000);
            ffmpeg.waitFor(60, TimeUnit.SECONDS);
            BattleNexusMod.LOG.info("[Battle Nexus demo] recorded {} frames ({} s), ffmpeg exit {}", written, written / FPS, ffmpeg.exitValue());
        } catch (Exception e) {
            BattleNexusMod.LOG.error("[Battle Nexus demo] finishing the recording failed", e);
        }
    }
}
