package com.battlenexus.core.dht;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class FriendKeysTest {
    private final UUID alice = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private final UUID bob = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    @Test
    void inviteIdIsTheSameFromBothSides() {
        var a = new InetSocketAddress("203.0.113.5", 40000);
        var b = new InetSocketAddress("198.51.100.7", 51000);
        assertEquals(FriendKeys.inviteId(a, b), FriendKeys.inviteId(b, a));
        assertNotEquals(FriendKeys.inviteId(a, b), FriendKeys.inviteId(a, new InetSocketAddress("198.51.100.7", 51001)));
    }

    @Test
    void keysDependOnAccountAndWindow() {
        assertArrayEquals(FriendKeys.presence(alice, 7), FriendKeys.presence(alice, 7));
        assertFalse(java.util.Arrays.equals(FriendKeys.presence(alice, 7), FriendKeys.presence(alice, 8)));
        assertFalse(java.util.Arrays.equals(FriendKeys.presence(alice, 7), FriendKeys.presence(bob, 7)));
        // Presence and inbox never share a key, so an invite is never mistaken for being online.
        assertFalse(java.util.Arrays.equals(FriendKeys.presence(alice, 7), FriendKeys.inbox(alice, 7)));
    }

    @Test
    void matchIdNeedsTheNonce() {
        String id = FriendKeys.inviteId(new InetSocketAddress("203.0.113.5", 1), new InetSocketAddress("203.0.113.6", 2));
        assertEquals(FriendKeys.matchId(id, "n1"), FriendKeys.matchId(id, "n1"));
        assertNotEquals(FriendKeys.matchId(id, "n1"), FriendKeys.matchId(id, "n2"));
    }
}
