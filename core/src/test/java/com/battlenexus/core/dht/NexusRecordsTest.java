package com.battlenexus.core.dht;

import com.battlenexus.core.crypto.Ed25519;
import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.identity.TestMojang;
import com.battlenexus.core.receipt.MatchReceipt;
import com.battlenexus.core.receipt.RatingReplay;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** BEP 44 items and Battle Nexus records on a private 25-node DHT over localhost UDP. */
class NexusRecordsTest {
    static final InetAddress LO = InetAddress.getLoopbackAddress();
    static final List<DhtClient> network = new ArrayList<>();
    static InetSocketAddress seed;
    static final Duration T = Duration.ofSeconds(5);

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

    static DhtClient player() throws Exception {
        return new DhtClient(new DatagramSocket(new InetSocketAddress(LO, 0)), null, true, List.of(seed));
    }

    @Test
    void anImmutableItemComesBackUnchanged() throws Exception {
        try (DhtClient a = player(); DhtClient b = player()) {
            byte[] value = "a battle receipt chunk".getBytes(StandardCharsets.UTF_8);
            byte[] target = a.putImmutable(value, T);
            assertArrayEquals(value, (byte[]) b.getImmutable(target, T));
            assertNull(b.getImmutable(DhtClient.sha1("never stored".getBytes()), Duration.ofSeconds(3)));
        }
    }

    @Test
    void aMutableItemCanOnlyBeUpdatedByItsKey() throws Exception {
        try (DhtClient a = player(); DhtClient b = player()) {
            KeyPair key = Ed25519.generate();
            byte[] salt = "test".getBytes();
            assertTrue(a.putMutable(key, salt, 1, "first", T) > 0);
            assertTrue(a.putMutable(key, salt, 2, "second", T) > 0);
            DhtClient.MutableItem got = b.getMutable(DhtClient.rawEd25519(key.getPublic()), salt, T);
            assertEquals(2, got.seq());
            assertArrayEquals("second".getBytes(), (byte[]) got.value());

            // Rolling back to an older version doesn't take: nodes holding version 2 refuse it, and a node that
            // held nothing yet may store it, but readers take the highest version they find.
            a.putMutable(key, salt, 1, "rollback", T);
            DhtClient.MutableItem after = b.getMutable(DhtClient.rawEd25519(key.getPublic()), salt, T);
            assertEquals(2, after.seq());
            assertArrayEquals("second".getBytes(), (byte[]) after.value());

            // A forged signature is refused by the node it is sent to.
            byte[] target = DhtClient.mutableTarget(DhtClient.rawEd25519(key.getPublic()), salt);
            byte[] token = (byte[]) a.query(seed, "get", Map.of("target", target)).get(3, TimeUnit.SECONDS).get("token");
            Map<String, Object> args = new HashMap<>();
            args.put("token", token);
            args.put("v", "forged");
            args.put("k", DhtClient.rawEd25519(key.getPublic()));
            args.put("seq", 3L);
            args.put("salt", salt);
            args.put("sig", new byte[64]);
            ExecutionException e = assertThrows(ExecutionException.class, () -> a.query(seed, "put", args).get(3, TimeUnit.SECONDS));
            assertEquals(206, ((DhtClient.KrpcError) e.getCause()).code);
            assertArrayEquals("second".getBytes(), (byte[]) b.getMutable(DhtClient.rawEd25519(key.getPublic()), salt, T).value());
        }
    }

    @Test
    void theSignedBufferMatchesBep44() {
        // BEP 44's test vector layout: 4:salt6:foobar3:seqi1e1:v12:Hello World!
        byte[] buf = DhtClient.signedBuffer("foobar".getBytes(), 1, Bencode.encode("Hello World!"));
        assertEquals("4:salt6:foobar3:seqi1e1:v12:Hello World!", new String(buf, StandardCharsets.US_ASCII));
    }

    @Test
    void aBigBlobIsSplitStoredAndReassembled() throws Exception {
        try (DhtClient a = player(); DhtClient b = player()) {
            byte[] data = new byte[3500];
            new Random(5).nextBytes(data);
            String id = new NexusRecords(a, T).putBlob(data);
            assertArrayEquals(data, new NexusRecords(b, T).getBlob(id));
        }
    }

    @Test
    void receiptsAndRecordsLetAnyoneRecomputeRatings() throws Exception {
        TestMojang mojang = new TestMojang();
        LocalIdentity alice = mojang.player("Alice"), bob = mojang.player("Bob");
        KeyPair aliceInstall = Ed25519.generate(), bobInstall = Ed25519.generate();
        String ai = Ed25519.encodePublic(aliceInstall.getPublic()), bi = Ed25519.encodePublic(bobInstall.getPublic());
        long t = System.currentTimeMillis() - 60_000;
        List<MatchReceipt> played = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            MatchReceipt r = new MatchReceipt(UUID.randomUUID().toString(), "SINGLES/LEVEL_50",
                    new MatchReceipt.Side(alice.uuid(), "Alice", alice.certificate(), ai),
                    new MatchReceipt.Side(bob.uuid(), "Bob", bob.certificate(), bi), i == 1 ? 2 : 1, 8, "s" + i, t + i, null, null);
            byte[] text = r.signedText().getBytes(StandardCharsets.UTF_8);
            played.add(r.withSig1(alice.sign(text)).withSig2(bob.sign(text)));
        }
        try (DhtClient a = player(); DhtClient crawler = player()) {
            NexusRecords mine = new NexusRecords(a, T);
            List<String> ids = new ArrayList<>();
            for (MatchReceipt r : played) ids.add(0, mine.putReceipt(r));
            assertTrue(mine.putRecord(aliceInstall, alice.uuid(), ids, 1) > 0);

            // Someone else, knowing only Alice's install key (it is in every receipt she signs):
            NexusRecords them = new NexusRecords(crawler, T);
            NexusRecords.PlayerRecord rec = them.getRecord(ai);
            assertEquals(alice.uuid(), rec.uuid());
            assertEquals(3, rec.receiptIds().size());
            List<MatchReceipt> fetched = new ArrayList<>();
            for (String id : rec.receiptIds()) fetched.add(them.getReceipt(id));
            RatingReplay.Result there = RatingReplay.replay(fetched, "SINGLES/LEVEL_50", mojang.trust());
            RatingReplay.Result here = RatingReplay.replay(played, "SINGLES/LEVEL_50", mojang.trust());
            assertEquals(3, there.counted());
            assertEquals(here.standings(), there.standings());
            assertEquals(2, there.of(alice.uuid()).wins());
        }
    }
}
