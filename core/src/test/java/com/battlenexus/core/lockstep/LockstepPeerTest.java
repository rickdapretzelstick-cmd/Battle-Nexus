package com.battlenexus.core.lockstep;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class LockstepPeerTest {

    /** Records what one end was told. */
    static final class Ear implements LockstepPeer.Listener {
        LockstepPeer.Hello peerHello;
        int[] seed;
        Boolean side1;
        final List<String> choices = new ArrayList<>();
        final List<String> peerStates = new ArrayList<>();
        String abort;
        Boolean abortByPeer;
        Integer peerWinner;

        @Override public void onPeerHello(LockstepPeer.Hello peer) { peerHello = peer; }
        @Override public void onSeed(int[] s, boolean localIsSide1) { seed = s; side1 = localIsSide1; }
        @Override public void onRemoteChoice(int seq, String choice, String peerState) {
            assertEquals(choices.size(), seq, "choices delivered out of order");
            choices.add(choice);
            peerStates.add(peerState);
        }
        @Override public void onPeerResult(int winnerSide, String peerState) { peerWinner = winnerSide; }
        @Override public void onAbort(String reason, boolean byPeer) { abort = reason; abortByPeer = byPeer; }
    }

    /** Two ends joined by queues; messages move only when pumped, so tests control the timing. */
    static final class Pair {
        final UUID match = UUID.randomUUID();
        final UUID ida = UUID.fromString("00000000-0000-0000-0000-00000000000a");
        final UUID idb = UUID.fromString("00000000-0000-0000-0000-00000000000b");
        final Deque<String> toA = new ArrayDeque<>(), toB = new ArrayDeque<>();
        final Ear earA = new Ear(), earB = new Ear();
        final List<String> seenByB = new ArrayList<>();
        UnaryOperator<String> tamperToB = UnaryOperator.identity();
        final LockstepPeer a = new LockstepPeer(match, ida, idb, toB::add, earA);
        final LockstepPeer b = new LockstepPeer(match, idb, ida, toA::add, earB);

        void pump() {
            while (!toA.isEmpty() || !toB.isEmpty()) {
                while (!toB.isEmpty()) {
                    String m = tamperToB.apply(toB.poll());
                    seenByB.add(m);
                    b.receive(m);
                }
                while (!toA.isEmpty()) a.receive(toA.poll());
            }
        }

        Pair handshake(String fpA, String fpB) {
            a.sendHello("Alice", fpA, "singles-50", List.of("{\"species\":\"garchomp\"}"));
            b.sendHello("Bob", fpB, "singles-50", List.of("{\"species\":\"tyranitar\"}", "{\"species\":\"gengar\"}"));
            pump();
            return this;
        }

        Pair handshake() {
            return handshake("rules-1", "rules-1");
        }
    }

    private static String type(String msg) {
        return JsonParser.parseString(msg).getAsJsonObject().get("t").getAsString();
    }

    @Test
    void bothEndsAgreeOnTheSeedAndOppositeSides() {
        Pair p = new Pair().handshake();
        assertNotNull(p.earA.seed);
        assertArrayEquals(p.earA.seed, p.earB.seed, "the two games derived different seeds");
        assertEquals(4, p.earA.seed.length);
        assertTrue(p.earA.side1, "a's UUID sorts first, so a is side 1");
        assertFalse(p.earB.side1);
        assertEquals(2, p.earA.peerHello.team().size(), "a did not get b's team");
        assertEquals("Alice", p.earB.peerHello.name());
        assertNull(p.earA.abort);
        assertNull(p.earB.abort);
    }

    @Test
    void partnerTravelsInTheHelloAndIsEmptyWhenNotSent() {
        Pair p = new Pair();
        p.a.sendHello("Alice", "rules-1", "singles-50", List.of("{\"species\":\"garchomp\"}"), "{\"species\":\"cobblemon:pikachu\",\"aspects\":[]}");
        p.b.sendHello("Bob", "rules-1", "singles-50", List.of("{\"species\":\"tyranitar\"}"));
        p.pump();
        assertEquals("{\"species\":\"cobblemon:pikachu\",\"aspects\":[]}", p.earB.peerHello.partner());
        assertEquals("", p.earA.peerHello.partner(), "an older game sends no partner");
        assertNull(p.earA.abort);
        assertNull(p.earB.abort);
    }

    @Test
    void seedDiffersBetweenMatches() {
        assertFalse(Arrays.equals(new Pair().handshake().earA.seed, new Pair().handshake().earA.seed));
    }

    @Test
    void simultaneousChoiceIsNotShownBeforeTheOtherCommits() {
        Pair p = new Pair().handshake();
        p.seenByB.clear();
        p.a.localChoice("{\"move\":\"earthquake\"}", "state-1", true);
        p.pump();
        // b has a's commitment but not a's move: b could still change its own choice otherwise.
        assertTrue(p.seenByB.stream().map(LockstepPeerTest::type).toList().contains("commit"));
        assertFalse(p.seenByB.stream().map(LockstepPeerTest::type).toList().contains("reveal"), "a's move leaked before b committed");
        assertTrue(p.earB.choices.isEmpty());
        assertTrue(p.a.hasPendingReveal());

        p.b.localChoice("{\"move\":\"crunch\"}", "state-1", true);
        p.pump();
        assertEquals(List.of("{\"move\":\"earthquake\"}"), p.earB.choices);
        assertEquals(List.of("{\"move\":\"crunch\"}"), p.earA.choices);
        assertEquals(List.of("state-1"), p.earA.peerStates);
        assertFalse(p.a.hasPendingReveal());
        assertFalse(p.b.hasPendingReveal());
    }

    @Test
    void choiceWhenTheOtherIsNotChoosingIsShownAtOnce() {
        Pair p = new Pair().handshake();
        p.b.localChoice("{\"switch\":1}", "state-7", false);
        p.pump();
        assertEquals(List.of("{\"switch\":1}"), p.earA.choices);
    }

    @Test
    void manyTurnsArriveInOrder() {
        Pair p = new Pair().handshake();
        for (int i = 0; i < 20; i++) {
            if (i % 2 == 0) {
                p.a.localChoice("a" + i, "s" + i, true);
                p.b.localChoice("b" + i, "s" + i, true);
            } else {
                p.b.localChoice("b" + i, "s" + i, true);
                p.pump();
                p.a.localChoice("a" + i, "s" + i, true);
            }
            p.pump();
        }
        assertEquals(20, p.earA.choices.size());
        assertEquals("b19", p.earA.choices.get(19));
        assertEquals("a19", p.earB.choices.get(19));
        assertNull(p.earA.abort);
    }

    @Test
    void aChangedMoveIsCaughtAndVoidsTheMatch() {
        Pair p = new Pair().handshake();
        p.tamperToB = m -> {
            JsonObject o = JsonParser.parseString(m).getAsJsonObject();
            if (o.get("t").getAsString().equals("reveal")) o.addProperty("choice", "{\"move\":\"swordsdance\"}");
            return o.toString();
        };
        p.a.localChoice("{\"move\":\"earthquake\"}", "s", false);
        p.pump();
        assertTrue(p.earB.choices.isEmpty(), "a tampered move was accepted");
        assertNotNull(p.earB.abort);
        assertTrue(p.earB.abort.contains("does not match"), p.earB.abort);
        assertEquals(Boolean.TRUE, p.earA.abortByPeer, "a was not told the match is void");
    }

    @Test
    void aChangedSeedRevealIsCaught() {
        Pair p = new Pair();
        p.tamperToB = m -> {
            JsonObject o = JsonParser.parseString(m).getAsJsonObject();
            if (o.get("t").getAsString().equals("seed")) o.addProperty("nonce", "00ff");
            return o.toString();
        };
        p.handshake();
        assertNull(p.earB.seed);
        assertNotNull(p.earB.abort);
        assertTrue(p.earB.abort.contains("seed"), p.earB.abort);
    }

    @Test
    void differentModsAreNotPaired() {
        Pair p = new Pair().handshake("rules-1", "rules-2");
        assertNotNull(p.earA.abort);
        assertTrue(p.earA.abort.contains("different rules"), p.earA.abort);
        assertNull(p.earA.seed, "battle started despite different rules");
        assertNull(p.earB.seed);
    }

    @Test
    void helloFromTheWrongPlayerIsRefused() {
        Pair p = new Pair();
        p.tamperToB = m -> m.replace("00000000-0000-0000-0000-00000000000a", "00000000-0000-0000-0000-0000000000ff");
        p.handshake();
        assertNotNull(p.earB.abort);
        assertTrue(p.earB.abort.contains("wrong player"), p.earB.abort);
    }

    @Test
    void moveBeforeTheSeedIsIgnoredAndCommitsCannotRepeat() {
        Pair p = new Pair();
        p.a.localChoice("x", "s", false); // not seeded: nothing is sent
        assertTrue(p.toB.isEmpty());
        p.handshake();
        p.b.receive("{\"t\":\"commit\",\"match\":\"" + p.match + "\",\"seq\":0,\"hash\":\"h\"}");
        p.b.receive("{\"t\":\"commit\",\"match\":\"" + p.match + "\",\"seq\":0,\"hash\":\"h\"}");
        assertNotNull(p.earB.abort);
    }

    @Test
    void otherMatchesTrafficIsIgnored() {
        Pair p = new Pair().handshake();
        p.b.receive("{\"t\":\"abort\",\"match\":\"" + UUID.randomUUID() + "\",\"reason\":\"x\"}");
        assertNull(p.earB.abort);
        assertFalse(p.b.aborted());
    }

    @Test
    void resultsAndAbortsReachTheOtherEnd() {
        Pair p = new Pair().handshake();
        p.a.sendResult(1, "final");
        p.pump();
        assertEquals(1, p.earB.peerWinner);
        p.b.abort("player left");
        p.pump();
        assertEquals("player left", p.earA.abort);
        assertTrue(p.earA.abortByPeer);
        assertFalse(p.earB.abortByPeer);
    }

    @Test
    void flushRevealsAWaitingChoice() {
        Pair p = new Pair().handshake();
        p.a.localChoice("m", "s", true);
        p.pump();
        assertTrue(p.earB.choices.isEmpty());
        p.a.flushPendingReveal();
        p.pump();
        assertEquals(List.of("m"), p.earB.choices);
    }
}
