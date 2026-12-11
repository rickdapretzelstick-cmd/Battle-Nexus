package com.battlenexus.core.net;

import com.battlenexus.core.dht.DhtClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Map;

/**
 * Not a pass/fail test: prints how this computer's router treats Battle Nexus traffic. Needs internet:
 * {@code gradlew :core:test -PrealDht=true --tests *NetworkProbeTest* -i}. Only asks questions; changes nothing.
 */
class NetworkProbeTest {

    @Test
    @EnabledIfSystemProperty(named = "nexus.realDht", matches = "true")
    void describeThisNetwork() throws Exception {
        try (DhtClient dht = DhtClient.open()) {
            byte[] key = new byte[20];
            new SecureRandom().nextBytes(key);
            dht.getPeers(key, Duration.ofSeconds(8));
            Map<InetSocketAddress, Integer> votes = dht.externalAddressVotes();
            System.out.println("[probe] local UDP port " + dht.localPort());
            votes.forEach((a, n) -> System.out.println("[probe] seen as " + a + " by " + n + " nodes"));
            long ports = votes.keySet().stream().map(InetSocketAddress::getPort).distinct().count();
            boolean samePort = votes.keySet().stream().allMatch(a -> a.getPort() == dht.localPort());
            System.out.println("[probe] NAT: " + (votes.isEmpty() ? "no answers" : ports > 1 ? "SYMMETRIC (a new port for every destination)"
                    : samePort ? "keeps the port (easy)" : "one port for every destination (cone)"));
        }
        // Hairpin: can two games behind this router reach each other through its public address?
        try (DhtClient a = DhtClient.open(); DhtClient b = DhtClient.open()) {
            byte[] key = new byte[20];
            new SecureRandom().nextBytes(key);
            a.getPeers(key, Duration.ofSeconds(5));
            b.getPeers(key, Duration.ofSeconds(5));
            InetSocketAddress bOut = b.externalAddress(), aOut = a.externalAddress();
            java.util.concurrent.CountDownLatch got = new java.util.concurrent.CountDownLatch(1);
            b.onRawDatagram((from, data) -> { if (new String(data, StandardCharsets.US_ASCII).startsWith("hairpin")) got.countDown(); });
            boolean ok = false;
            if (aOut != null && bOut != null) {
                for (int i = 0; i < 10 && !ok; i++) {
                    b.sendRaw(aOut, "hairpin-open".getBytes(StandardCharsets.US_ASCII)); // as hole punching does
                    a.sendRaw(bOut, "hairpin".getBytes(StandardCharsets.US_ASCII));
                    ok = got.await(300, java.util.concurrent.TimeUnit.MILLISECONDS);
                }
            }
            System.out.println("[probe] hairpin (two games behind this router via its public address): " + (ok ? "WORKS" : "BLOCKED"));
        }
        // UPnP: does the router offer automatic port opening?
        String search = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n"
                + "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n\r\n";
        try (DatagramSocket s = new DatagramSocket()) {
            s.setSoTimeout(3000);
            byte[] q = search.getBytes(StandardCharsets.US_ASCII);
            s.send(new DatagramPacket(q, q.length, new InetSocketAddress("239.255.255.250", 1900)));
            int found = 0;
            try {
                while (true) {
                    DatagramPacket r = new DatagramPacket(new byte[2048], 2048);
                    s.receive(r);
                    found++;
                    for (String line : new String(r.getData(), 0, r.getLength(), StandardCharsets.US_ASCII).split("\r\n")) {
                        String l = line.toLowerCase();
                        if (l.startsWith("server:") || l.startsWith("location:") || l.startsWith("st:")) System.out.println("[probe] upnp " + line);
                    }
                }
            } catch (SocketTimeoutException done) {
                System.out.println("[probe] UPnP gateways answering: " + found);
            }
        }
    }
}
