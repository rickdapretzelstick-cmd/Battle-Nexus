package com.battlenexus.core.crawler;

import com.battlenexus.core.crypto.Ed25519;
import com.battlenexus.core.dht.DhtClient;
import com.battlenexus.core.dht.NexusRecords;
import com.battlenexus.core.dht.PlayerIndex;
import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.identity.TestMojang;
import com.battlenexus.core.receipt.MatchReceipt;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The player index and the leaderboard crawler, on a private 25-node DHT over localhost UDP. */
class CrawlerTest {
    static final InetAddress LO = InetAddress.getLoopbackAddress();
    static final List<DhtClient> network = new ArrayList<>();
    static InetSocketAddress seed;
    static final Duration T = Duration.ofSeconds(5);
    static final String FORMAT = "SINGLES/LEVEL_50";

    @BeforeAll
    static void buildNetwork() throws Exception {
        DhtClient first = new DhtClient(new DatagramSocket(new InetSocketAddress(LO, 0)), null, false, List.of());
        network.add(first);
        seed = new InetSocketAddress(LO, first.localPort());
        for (int i = 1; i < 25; i++) network.add(new DhtClient(new DatagramSocket(new InetSocketAddress(LO, 0)), null, false, List.of(seed)));
        for (int round = 0; round < 2; round++) {
            for (DhtClient n : network) n.getPeers(DhtClient.sha1(UUID.randomUUID().toString().getBytes()), Duration.ofSeconds(3));
        }
    }

    @AfterAll
    static void tearDown() {
        network.forEach(DhtClient::close);
    }

    static DhtClient client() throws Exception {
        return new DhtClient(new DatagramSocket(new InetSocketAddress(LO, 0)), null, true, List.of(seed));
    }

    /** A player: account plus install key. */
    record P(LocalIdentity id, KeyPair install) {
        String key() { return Ed25519.encodePublic(install.getPublic()); }
        MatchReceipt.Side side() { return new MatchReceipt.Side(id.uuid(), id.name(), id.certificate(), key()); }
    }

    static MatchReceipt play(P a, P b, int winnerSide, long at) {
        MatchReceipt r = new MatchReceipt(UUID.randomUUID().toString(), FORMAT, a.side(), b.side(), winnerSide, 9, "end" + at, at, null, null);
        byte[] text = r.signedText().getBytes(StandardCharsets.UTF_8);
        return r.withSig1(a.id().sign(text)).withSig2(b.id().sign(text));
    }

    @Test
    void everyCopyOfTheModDerivesTheSameIndexKey() {
        assertArrayEquals(PlayerIndex.sharedKey().getPublic().getEncoded(), PlayerIndex.sharedKey().getPublic().getEncoded());
        String k = Ed25519.encodePublic(Ed25519.generate().getPublic());
        assertEquals(k, PlayerIndex.toB64(PlayerIndex.raw(k)));
    }

    @Test
    void playersAddThemselvesToTheIndexAndAnyoneCanListThem() throws Exception {
        try (DhtClient a = client(); DhtClient b = client(); DhtClient reader = client()) {
            List<String> keys = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                String k = Ed25519.encodePublic(Ed25519.generate().getPublic());
                keys.add(k);
                assertTrue(new PlayerIndex(i % 2 == 0 ? a : b, T).add(k), "add " + i);
            }
            // Adding again only refreshes; it does not duplicate.
            assertTrue(new PlayerIndex(a, T).add(keys.get(0)));
            Set<String> listed = new PlayerIndex(reader, T).all();
            assertTrue(listed.containsAll(keys), "listed " + listed.size());
        }
    }

    @Test
    void theCrawlerFindsEveryoneRejectsForgeriesCountsHiddenLossesAndKeepsAnArchive(@TempDir Path dir) throws Exception {
        TestMojang mojang = new TestMojang();
        P alice = new P(mojang.player("Alice"), Ed25519.generate());
        P bob = new P(mojang.player("Bob"), Ed25519.generate());
        P cara = new P(mojang.player("Cara"), Ed25519.generate());
        long t = System.currentTimeMillis() - 3_600_000;
        MatchReceipt aliceBeatsBob = play(alice, bob, 1, t);
        MatchReceipt bobBeatsCara = play(bob, cara, 1, t + 60_000);
        MatchReceipt caraBeatsAlice = play(cara, alice, 1, t + 120_000);
        // A result signed by a fake "Mojang": must never count.
        TestMojang fake = new TestMojang();
        P forger = new P(fake.player("Forger"), Ed25519.generate());
        MatchReceipt forged = play(forger, alice, 1, t + 180_000);

        Path state = dir.resolve("state"), out = dir.resolve("site");
        try (DhtClient net = client(); DhtClient crawlerDht = client()) {
            NexusRecords recs = new NexusRecords(net, T);
            String ab = recs.putReceipt(aliceBeatsBob), bc = recs.putReceipt(bobBeatsCara), ca = recs.putReceipt(caraBeatsAlice);
            String fo = recs.putReceipt(forged);
            // Alice hides her loss to Cara and lists the forged win. Only Alice is in the index.
            assertTrue(recs.putRecord(alice.install(), alice.id().uuid(), List.of(ab, fo), 1) > 0);
            assertTrue(recs.putRecord(bob.install(), bob.id().uuid(), List.of(ab, bc), 1) > 0);
            assertTrue(recs.putRecord(cara.install(), cara.id().uuid(), List.of(bc, ca), 1) > 0);
            assertTrue(new PlayerIndex(net, T).add(alice.key()));

            Crawler.Summary s = new Crawler(crawlerDht, mojang.trust(), T, 1000).log(System.out::println).run(state, out);
            assertEquals(3, s.receipts(), "all three real results, through Bob and Cara");
            assertEquals(1, s.rejected(), "the forged one");
            assertEquals(3, s.players());

            JsonObject board = read(out.resolve("leaderboard").resolve(Crawler.fileName(FORMAT)));
            assertEquals(3, board.get("matches").getAsInt());
            assertEquals(3, board.getAsJsonArray("players").size());
            for (var p : board.getAsJsonArray("players")) {
                JsonObject o = p.getAsJsonObject();
                assertEquals(1, o.get("wins").getAsInt(), o.get("name").getAsString());
                assertEquals(1, o.get("losses").getAsInt(), o.get("name").getAsString() + " (Alice's hidden loss counts)");
                assertNotEquals("Forger", o.get("name").getAsString());
            }
            JsonObject index = read(out.resolve("leaderboard").resolve("index.json"));
            assertEquals(FORMAT, index.getAsJsonArray("formats").get(0).getAsJsonObject().get("format").getAsString());
            assertTrue(Files.exists(out.resolve("index.html")));
        }

        // Months later: the DHT has forgotten everything. The archive still gives the same ladder.
        String before = Files.readString(out.resolve("leaderboard").resolve(Crawler.fileName(FORMAT))).replaceAll("\"updated\": \"[^\"]*\"", "");
        try (DhtClient empty = new DhtClient(new DatagramSocket(new InetSocketAddress(LO, 0)), null, true, List.of())) {
            Crawler.Summary s = new Crawler(empty, mojang.trust(), Duration.ofSeconds(1), 1000).run(state, out);
            assertEquals(3, s.receipts());
            assertEquals(0, s.newReceipts());
        }
        String after = Files.readString(out.resolve("leaderboard").resolve(Crawler.fileName(FORMAT))).replaceAll("\"updated\": \"[^\"]*\"", "");
        assertEquals(before, after);
    }

    @Test
    void playersWhoMostlyPlayOneOpponentAreFlagged() {
        TestMojang mojang = new TestMojang();
        P a = new P(mojang.player("A"), Ed25519.generate()), b = new P(mojang.player("B"), Ed25519.generate());
        P c = new P(mojang.player("C"), Ed25519.generate());
        List<MatchReceipt> rs = new ArrayList<>();
        for (int i = 0; i < 10; i++) rs.add(play(a, b, 1, 1000L * i));
        rs.add(play(a, c, 1, 20_000));
        Set<UUID> flagged = Crawler.collusion(rs);
        assertEquals(Set.of(a.id().uuid(), b.id().uuid()), flagged);
        assertFalse(Crawler.collusion(rs.subList(0, 5)).contains(a.id().uuid()), "too few games to judge");
    }

    static JsonObject read(Path p) throws Exception {
        return JsonParser.parseString(Files.readString(p)).getAsJsonObject();
    }
}
