# Battle Nexus concept video: the prompt

## Title

Battle Nexus 1.0: Ranked Online Cobblemon Battles With No Server (Real Gameplay)

## Description

Battle Nexus 1.0 is out (now 1.0.1): a Cobblemon mod that lets you battle anyone online from your own world: no shared server, no hub, no host to trust.

How it works:
• Both games run the exact same battle from a shared random seed. Only moves travel between you.
• Every move is locked in (committed) before either side can see the other's, so nobody can react to your pick.
• If the two games ever disagree, the battle is called off: no faked wins.
• Your Pokémon are registered with where they came from. Caught, bred or traded is fine; spawned in or admin-made can't go on the ladder. Perfect stats are allowed: origin is what counts.
• Results are signed by both players' Minecraft accounts and shared over the BitTorrent DHT. A public Glicko-2 ladder is rebuilt from them every hour.
• Competitive rules: team preview (pick your lead without seeing theirs), Singles and Doubles (bring 6, pick 4), Species / Item / Sleep / OHKO / Evasion clauses, a 60-second turn timer and a 7-minute clock.
• A stadium builds itself around you, both trainers walk out, a VS intro shows your partner Pokémon, and battle music kicks in.

Version 1.0.1, for Minecraft 1.21.1 (Fabric) and Cobblemon 1.8.4. Bugs and ideas welcome in the comments.
License: MPL-2.0.

Code: https://github.com/rickdapretzelstick-cmd/Battle-Nexus

Music: "JRPG Epic Rock Battle Theme #1" by HydroGene (CC0, OpenGameArt).
Battle Nexus is a fan-made mod for Cobblemon. It is not affiliated with Nintendo, Game Freak, The Pokémon Company, Mojang or the Cobblemon team.

#Cobblemon #Minecraft #Pokemon #MinecraftMods

## The video

- 1920 x 1080, 30 fps, about 80 seconds, H.264 + AAC. Made to be watched without sound too: every point is on screen as text, and there is no voiceover.
- Look: the mod's own UI style. Near-black background (#0F1115), dark cards (#171A20) with thin borders (#2C313B), white text, one red accent (#E5484D). Headings in Bahnschrift. The mod's pixel logo.
- Motion: each element slides up and fades in, one after another. A short fade between scenes. A slow drift of faint pixel squares in the background.
- Sound: the bundled CC0 battle theme, faded in and faded out at the end.
- Real footage only: the in-game Nexus screen screenshot, with the player name covered. No AI-generated gameplay, and no Pokémon artwork.

## Scenes

1. **Title** (0–7 s): logo, "BATTLE NEXUS", "Ranked online battles for Cobblemon. No server needed."
2. **The problem** (7–15 s): online Cobblemon battles today need a shared server, anyone can spawn a perfect team, and there's no real ladder.
3. **The idea** (15–25 s): two cards, "Your world" and "Their world", with only moves passing between them. "Same seed, same moves, same battle."
4. **Fair play** (25–33 s): moves are committed before they are revealed, a desync voids the battle, and a turn timer stops stalling.
5. **Legit Pokémon** (33–41 s): registration with provenance (caught, bred, traded = ranked; spawned or admin-made = not). "Stats don't matter. Origin does."
6. **The ladder** (41–50 s): results signed by both Minecraft accounts, shared over the BitTorrent DHT, Glicko-2 rebuilt hourly, a public web page, and tiers named after Minecraft materials.
7. **Competitive rules** (50–59 s): team preview, Singles and Doubles (bring 6, pick 4), standard clauses, timers.
8. **The show** (59–66 s): the stadium builds itself, walk-outs, the VS intro with your partner, battle music.
9. **The Nexus screen** (66–74 s): the in-game screenshot, slowly zooming.
10. **Outro** (74–82 s): "Version 1.0.1 out now", GitHub link, music credit.

## Real gameplay (added 2026-12-12)

After "The show", 32.5 s of real footage recorded in game by the dev-only demo recorder (`./gradlew :fabric:runDemo`): a practice battle against Leader Cinder at Level 50. Clips, each with a "Recorded in game" caption: the stadium building itself, the walkout tunnel, the VS intro, the opening turns (Charizard goes down), Gyarados against Volcarona. Nothing staged or edited inside the clips; the test player is named "Trainer", so no real account names appear. Total length 1:54.

Render: `python video/make_video.py <ffmpeg> video/nexus_screen.png video/battle-nexus-1.0.1.mp4 <battle.ogg> video/footage/battle.mp4`
