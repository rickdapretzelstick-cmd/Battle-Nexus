package com.battlenexus.fabric.client;

/**
 * Implemented on the integrated server by a mixin: opens the world to the Nexus relay only. Unlike
 * "Open to LAN" it listens on this computer's loopback address and announces nothing on the local
 * network, so the only way in is through the relay connection this game itself makes.
 */
public interface OnlineHosting {
    /** Starts listening on 127.0.0.1:{@code port}; returns the port. Must run on the client thread. */
    int battleNexus$openOnline(int port) throws java.io.IOException;
}
