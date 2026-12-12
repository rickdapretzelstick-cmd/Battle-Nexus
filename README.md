# Cobblemon Battle Nexus

**Version 1.0.0 (first release).**

A Fabric mod for **Minecraft 1.21.1** and **Cobblemon 1.8.4** that adds ranked online battles between players' own single-player worlds. Nothing is hosted.

- **Find Match** (press **N**): queue for Singles or Doubles at Level 50 or 100. Players find each other through the BitTorrent DHT and connect directly. When their routers won't allow a direct connection, they go through a volunteer player's game.
- **Battles stay in your own world.** Both games run the same seeded battle and exchange only choices (lockstep). A desync or a tampered move calls the battle off.
- **Real accounts, signed results.** Each player proves their Minecraft account with the Mojang-issued key. Both players sign the result, and anyone can check that signature later, offline.
- **Public ladder.** A GitHub Actions job collects signed results from the DHT every hour and publishes the ladder to GitHub Pages: https://rickdapretzelstick-cmd.github.io/Battle-Nexus/
- **Competitive rules:** team preview (your lead stays hidden until both pick), Singles and Doubles (bring 6, pick 4), Species / Item / Sleep / OHKO / Evasion / Moody clauses, no Mythical or restricted legendaries on the ladder, a 60-second turn timer and a 7-minute clock.
- **The show:** a stadium builds itself around you, both trainers walk out, a VS intro with your partner Pokémon, and battle music on its own slider.
- **Also:** registering your team with origin checks (legitimate catches, not stats), friends and challenges, history, and practice battles against AI trainers.

## Download

The latest mod jar is always in [mod/](mod/): [battle-nexus.jar](mod/battle-nexus.jar).

## Build

```
./gradlew build                 # mod jar: fabric/build/libs/
./gradlew :fabric:runGametest   # in-game tests
./gradlew :core:crawl --args="--state site/data --out site"   # build the ladder locally
```

Requires Java 21. See [DEVELOPMENT.md](DEVELOPMENT.md) for the status of every feature and how to test it. The design is in [docs/SERVERLESS_PLAN.md](docs/SERVERLESS_PLAN.md).

## Requirements

Minecraft 1.21.1, Fabric Loader 0.20+, Fabric API, Cobblemon 1.8.4. Mega Showdown is optional. Both players need the same Battle Nexus version.

## License

[MPL-2.0](LICENSE). Music credits: [CREDITS.md](CREDITS.md). Battle Nexus is a fan-made Cobblemon addon, not affiliated with Nintendo, Game Freak, The Pokémon Company, Mojang or the Cobblemon team.
