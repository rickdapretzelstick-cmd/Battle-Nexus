package com.battlenexus.core.dht;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * DHT keys for friends, with nothing hosted.
 *
 * <ul>
 * <li><b>Presence</b>: a game announces itself under its own account's presence key for the current
 * ten-minute window; a friend looks the key up to see that it's online, and where.</li>
 * <li><b>Inbox</b>: to invite someone, a game announces itself under that player's inbox key. The invited
 * game sees the address, connects, and both prove their Minecraft accounts before anything is shown, so
 * an announcement by someone else can't pass for a friend.</li>
 * </ul>
 */
public final class FriendKeys {
    private FriendKeys() {}

    public static byte[] presence(UUID account, long window) {
        return Rendezvous.sha1("battle-nexus/v1/presence/" + account + "/" + window);
    }

    public static byte[] inbox(UUID account, long window) {
        return Rendezvous.sha1("battle-nexus/v1/inbox/" + account + "/" + window);
    }

    /** The invite connection's id: the same on both sides, from the two addresses. */
    public static String inviteId(InetSocketAddress a, InetSocketAddress b) {
        String x = a.toString(), y = b.toString();
        return "battle-nexus/v1/invite|" + (x.compareTo(y) < 0 ? x + "|" + y : y + "|" + x);
    }

    /** The match an accepted invite starts: from the invite and the inviter's nonce. */
    public static UUID matchId(String inviteId, String nonce) {
        return UUID.nameUUIDFromBytes((inviteId + "|match|" + nonce).getBytes(StandardCharsets.UTF_8));
    }
}
