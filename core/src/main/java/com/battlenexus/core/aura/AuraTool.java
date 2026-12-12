package com.battlenexus.core.aura;

import com.battlenexus.core.crypto.Ed25519;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.List;

/**
 * The creator's tool for auras (./gradlew :core:aura --args="..."):
 * <pre>
 *   list                      who has which aura
 *   give supporter SomeName   give an aura (creator, alpha, supporter, builder); replaces any they had
 *   take SomeName             take it away
 *   keygen                    make the signing key (once; refuses if one exists)
 * </pre>
 * Every change is signed with the private key in {@code ~/.battle-nexus/aura-signing-key.txt} and written to
 * {@code auras/auras.json}. Push it to GitHub and every game picks it up within half an hour.
 */
public final class AuraTool {
    static final Path LIST = Path.of("auras", "auras.json");

    public static void main(String[] args) throws Exception {
        Path keyFile = Path.of(System.getProperty("nexus.auraKey",
                Path.of(System.getProperty("user.home"), ".battle-nexus", "aura-signing-key.txt").toString()));
        if (args.length == 0) { usage(); return; }
        switch (args[0]) {
            case "keygen" -> {
                if (Files.exists(keyFile)) { System.out.println("A signing key already exists: " + keyFile + " (not replaced)."); return; }
                KeyPair kp = Ed25519.generate();
                Files.createDirectories(keyFile.getParent());
                Files.writeString(keyFile, Ed25519.encodePublic(kp.getPublic()) + "\n" + Ed25519.encodePrivate(kp.getPrivate()) + "\n", StandardCharsets.UTF_8);
                System.out.println("Signing key written to " + keyFile + ". Keep it private and back it up.");
                System.out.println("PUBLIC " + Ed25519.encodePublic(kp.getPublic()));
            }
            case "list" -> {
                AuraList l = load();
                System.out.println("Aura list version " + l.version() + ":");
                for (var e : l.entries().entrySet()) System.out.println("  " + e.getValue().title + ": " + l.displayName(e.getKey()));
            }
            case "give", "take" -> {
                boolean give = args[0].equals("give");
                if (args.length != (give ? 3 : 2)) { usage(); return; }
                Aura aura = give ? Aura.byId(args[1]) : null;
                if (give && aura == null) { System.out.println("Unknown aura '" + args[1] + "': creator, alpha, supporter or builder."); return; }
                String name = args[give ? 2 : 1];
                if (!name.matches("[A-Za-z0-9_]{1,16}")) { System.out.println("'" + name + "' is not a Minecraft name."); return; }
                List<String> key = Files.readAllLines(keyFile, StandardCharsets.UTF_8);
                KeyPair kp = Ed25519.decode(key.get(0), key.get(1));
                if (!key.get(0).trim().equals(AuraList.CREATOR_KEY)) {
                    System.out.println("This key is not the one built into the mod: games would ignore the list. Nothing changed.");
                    return;
                }
                AuraList next = load().with(name, aura);
                Files.createDirectories(LIST.getParent());
                Files.writeString(LIST, next.toSignedJson(kp.getPrivate(), key.get(0).trim()), StandardCharsets.UTF_8);
                AuraList.parseVerified(Files.readString(LIST), AuraList.CREATOR_KEY); // check what we wrote
                System.out.println((give ? "Gave " + aura.title + " to " + name : "Took the aura from " + name)
                        + ". Signed list version " + next.version() + " written to " + LIST + ": push it to GitHub.");
            }
            default -> usage();
        }
    }

    private static AuraList load() throws Exception {
        return Files.exists(LIST) ? AuraList.parseVerified(Files.readString(LIST), AuraList.CREATOR_KEY) : AuraList.empty();
    }

    private static void usage() {
        System.out.println("Usage: list | give <creator|alpha|supporter|builder> <MinecraftName> | take <MinecraftName> | keygen");
    }
}
