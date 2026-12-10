# Cobblemon Battle Nexus — Technical Investigation

Status: investigation complete for Phase 0. Written 2026-12-06.
Every claim below is tagged:

- **[V]** verified by reading the current source or the official release metadata
- **[U]** unverified: inferred, or read only in summary. Must be confirmed at compile time or in-game before code depends on it.

---

## 1. Technical architecture

### 1.1 The constraint that decides everything

A Cobblemon battle is a `PokemonBattle` object living inside **one** Minecraft server JVM. It talks to its own embedded Showdown engine, and the battle actors are `ServerPlayer`s of that server **[V]** (`BattleBuilder.pvp1v1(player1: ServerPlayer, player2: ServerPlayer, ...)`).

So two players from different worlds can only fight a *real* Cobblemon battle if both are **connected to the same Minecraft server at the same time**. No supported mechanism moves a live battle between unrelated servers, and building one would mean writing our own battle engine, which the project rules out.

That leads to the architecture below.

### 1.2 Chosen architecture: host mode (peer-hosted battles + small serverless backend)

**Decided 2026-12-06 (owner).** It replaces the earlier dedicated-hub design: no Minecraft server is rented or hosted. This works the way Essential's world hosting does. One player's game runs the battle, and a small web backend handles introductions, accounts and records.

```
  PLAYER A (host)                                  PLAYER B (guest)
  ┌─────────────────────────────┐                  ┌──────────────────────────┐
  │ Minecraft client + mods     │                  │ Minecraft client + mods  │
  │  └─ integrated server       │  P2P tunnel      │  └─ local proxy          │
  │     (temporary ARENA world, │◄════════════════►│     127.0.0.1:<port>     │
  │      not A's real save)     │  direct (ICE) or │                          │
  │     REAL Cobblemon battle   │  relay fallback  │                          │
  └──────────────┬──────────────┘                  └────────────┬─────────────┘
                 │ HTTPS                                        │ HTTPS
                 ▼                                              ▼
        ┌────────────────────────────────────────────────────────────────┐
        │ Nexus Backend (serverless HTTP: no Minecraft server)           │
        │  Mojang-verified accounts · friends · snapshot registry ·      │
        │  provenance anchors · matchmaking + connection signaling ·     │
        │  match tickets · result reports · Glicko-2 ratings · history   │
        └────────────────────────────────────────────────────────────────┘
                 ▲
                 │ signed snapshots + provenance anchors (optional)
  Participating Cobblemon servers (Battle Nexus ORIGIN role) / Integration API
```

**How a match runs**
1. Both players are matched (queue) or one challenges a friend. The backend issues a **match ticket**: match id, format, both players' registered team hashes, who hosts, and connection signaling data.
2. The host's client starts the **arena**: a temporary, hidden save created by our mod (one stadium, void world). The player's real save is never loaded, so neither player's original world needs to run and no real Pokémon is at risk.
3. The guest's client connects through the P2P tunnel. The arena runs as a LAN-style integrated server in online mode, so the host's server checks the guest's identity with Mojang.
4. Both teams are fetched from the backend by snapshot hash and rebuilt into temporary `PartyStore`s. A real battle starts with `BattleBuilder.pvp1v1(..., cloneParties = true, partyAccessor = snapshotParty)` (see §3).
5. When `BATTLE_VICTORY` / `BATTLE_FLED` fires, **both** clients send the result and battle-log hash to the backend. The arena is then deleted and the guest disconnects.

| Component | What it is | Runs where |
|---|---|---|
| **Nexus Core** | Pure-Java library: snapshot model, format and rule engine, legality validator, provenance verdicts, Glicko-2, battle-log hashing. Unit-tested. | Inside the mod (logic the backend needs is ported to it or shared through test vectors) |
| **Battle Nexus mod (client + integrated server)** | **Required on every player's client.** Registrar NPC and GUIs, registration and provenance stamps, arena creation, host/guest roles, P2P tunnel, battle orchestration, result reporting | Players' games |
| **Battle Nexus mod, `ORIGIN` role** | The same jar on a dedicated Cobblemon server. Provenance stamping, server-signed snapshot export, Registrar NPC. | Participating servers (optional) |
| **Nexus Backend** | Small serverless HTTP API and database. It **never runs battles**. | Free or cheap serverless tier (platform: decision D5) |
| **Relay (TURN)** | Forwards tunnel traffic only when the two players cannot connect directly | Hosted relay provider (bandwidth cost) |
| *Hosted Arena (optional, later)* | The same mod on a dedicated server as a neutral host for ranked, used **only** if replay verification (§5.3) proves impossible | Not planned unless needed |

**Why host mode**
- No Minecraft server costs. Battles run on players' own PCs, and anyone can battle from home.
- Still uses the real Cobblemon engine: the integrated server is a normal Minecraft server, so everything in §3 applies.
- The trade-offs (host trust, the client mod requirement, NAT traversal) are covered in §5 and §8.

### 1.3 Module layout (Gradle multi-project)

```
battle-nexus/
  core/              pure Java 21: model, rules, ratings, provenance, log hashing (JUnit 5)
  fabric/            one Fabric mod jar, Minecraft 1.21.1, depends on core + Cobblemon
    registrar/       NPC, server-side menus
    registration/    snapshot export, provenance stamping and ledger
    arena/           temporary arena world, stadium layout, player placement, cleanup
    battle/          snapshot → PartyStore, battle start, result capture
    net/             backend client, P2P tunnel (ICE/STUN/TURN), local proxy
    origin/          dedicated-server role: server keys, signed export
    compat/mega/     optional Mega Showdown integration (loaded only if present)
  backend/           Nexus Backend (Phase 3+)
```

Subsystems talk only through interfaces (`NexusBackend`, `SnapshotCodec`, `FormatRegistry`, `ArenaManager`, `BattleOrchestrator`, `Tunnel`). Networking, matchmaking, battle management, storage and GUI stay separate. `NexusBackend` has a **local file-backed implementation** for Phases 1–2, so everything up to LAN battles can be tested without the backend existing. It is labeled 🧪 in DEVELOPMENT.md wherever it stands in for real backend behavior.

---

## 2. Dependency and compatibility report

| Dependency | Version | Status | Notes |
|---|---|---|---|
| Minecraft | 1.21.1 | **[V]** | Cobblemon `main` has `mc_version = 1.21.1` |
| Java | 21 | **[V]** | Temurin 21.0.12 is installed on this machine |
| Fabric Loader | 0.20.1 | **[V]** | in use, builds and runs |
| Fabric Loom | 1.17.21 + Gradle 9.8.2 | **[V]** | Loom 1.18+ needs a Java 25 JVM to *run Gradle*, so 1.17.x is the newest line for a Java 21-only machine. Mods still target Java 21 either way. |
| Kotlin Gradle plugin | 2.2.20 | **[V]** | applied only so Loom remaps Kotlin metadata inside Cobblemon. Without it Cobblemon crashes in dev with `ClassNotFoundException: net.minecraft.class_2960`. |
| Fabric API | 0.116.19+1.21.1 (2026-12-04) | **[V]** | the only required dependency of Cobblemon 1.8.4 |
| **Cobblemon** | **1.8.4** (2026-10-27), Fabric file `Cobblemon-fabric-1.8.4+1.21.1.jar` | **[V]** | newest release for 1.21.1. `main` is already a 1.8.5 snapshot. License MPL-2.0. |
| Fabric Language Kotlin | 1.13.6+kotlin.2.2.20 | **[V]** | **bundled inside Cobblemon 1.8.4** (jar-in-jar), so players need nothing extra |
| Cobblemon Maven coordinates | `com.cobblemon:fabric:1.8.4+1.21.1` on `https://maven.impactdev.net/repository/development/` | **[V]** | resolves and compiles |
| **Mega Showdown** (optional) | `1.4+1.8.4+1.21.1-release` (2026-11-20) | **[V]** | built against Cobblemon 1.8.4. Requires Architectury API, owo-lib, Accessories, Fabric API, Cobblemon. |
| ice4j (P2P: ICE/STUN/TURN) | latest | [U] | Jitsi, Apache-2.0, pure Java. Bundled with jar-in-jar. Alternatives are evaluated in Phase 3. |

**Compatibility consequences**
1. **Both players must run matching mod sets.** The host's integrated server enforces registry sync, the same as any server. Each client sends the backend a **compatibility fingerprint** (Minecraft, Cobblemon, Battle Nexus and Mega Showdown versions, plus any content mods that add species or items). Matchmaking only pairs players with equal fingerprints. Friend challenges show a clear "version mismatch" message instead of a failed connection.
2. Snapshots carry the Cobblemon version that produced them. Cobblemon's DataFixer schemas (`CobblemonSchemas.wrapCodec`, **[V]**) upgrade older data on load. Snapshots from a *newer* Cobblemon than the host runs are rejected.
3. **Mega Showdown** needs nothing special now: when both players have it, Mega formats are offered. When either lacks it, only non-Mega formats match. (This replaces the "two Hub profiles" idea, D3.)
4. **Mega Showdown license (v2.1)** is not open source. Add-ons ("sidemods") that interact with it are allowed *without permission* as long as they do not copy or heavily derive from its source. Redistributing on Modrinth or CurseForge needs prior written approval, and commercial use is banned. Our integration only calls its public behavior (aspects, items, Showdown choices). This is not legal advice. Before public release, ask the author on their Discord.

**What needs which install**

| Feature | Player client | Dedicated Cobblemon server | Backend |
|---|---|---|---|
| Battling (host or guest) | **Battle Nexus + Cobblemon (required)** | — | yes |
| Registrar NPC and GUI | Battle Nexus | Battle Nexus (optional, ORIGIN role) | — |
| Registering from singleplayer | Battle Nexus | — | yes |
| Registering from a server, with server signature | nothing extra on the client for the export | Battle Nexus (ORIGIN) | yes |
| Mega formats | Mega Showdown + its libraries (both players) | Mega Showdown (so snapshots contain mega stones) | — |
| Server without any integration | — | ✗ **impossible**: its data is unreachable | — |

---

## 3. How Cobblemon battles are started (verified against `main`, 1.8.5-SNAPSHOT)

In host mode, the "server" in everything below is the **host player's integrated server** running the arena world. The API is the same.

**Entry points [V]**
```kotlin
// BattleBuilder — validates, then delegates to BattleRegistry
@JvmOverloads fun pvp1v1(player1: ServerPlayer, player2: ServerPlayer,
    leadingPokemonPlayer1: UUID? = null, leadingPokemonPlayer2: UUID? = null,
    battleFormat: BattleFormat = BattleFormat.GEN_9_SINGLES,
    cloneParties: Boolean = false, healFirst: Boolean = false,
    partyAccessor: (ServerPlayer) -> PartyStore = { it.party() }): BattleStartResult

@JvmOverloads fun pvp2v2(players: List<ServerPlayer>, leadingPokemon: List<UUID>,
    battleFormat: BattleFormat = BattleFormat.GEN_9_MULTI, cloneParties, healFirst, partyAccessor)

// BattleRegistry — no validation, just starts
fun startBattle(battleFormat: BattleFormat, side1: BattleSide, side2: BattleSide,
    canPreempt: Boolean = true): BattleStartResult   // SuccessfulBattleStart | ErroredBattleStart
```

**The key finding: `partyAccessor`.** `pvp1v1` lets us supply *any* `PartyStore` for each player. The host builds a **temporary, in-memory `PartyStore`** for each player from their registered snapshots and passes it in with `cloneParties = true`. Then:
- the arena world's own player parties are never used,
- the original Pokémon (in a save file or on another server) is not even loaded, so it **cannot** be overwritten,
- each `BattlePokemon` comes from `safeCopyOf`, which clones the Pokémon and marks it as a battle clone and uncatchable **[V]**. XP is only awarded when `effectedPokemon == originalPokemon` **[V]**, so clones earn nothing.

**Formats [V]**: `BattleFormat(mod, battleType, ruleSet, gen = 9, adjustLevel = -1)`. `adjustLevel` gives us level-50 and level-100 formats for free (Cobblemon sets the level on the battle copy and heals it). The ruleset is passed to Showdown through `toFormatJSON()`.

**Doubles caveat**: `BattleFormat.GEN_9_DOUBLES` exists **[V]**, but `pvp2v2` is for *four* players (`GEN_9_MULTI`). One-player-per-side doubles has to go through `BattleRegistry.startBattle` directly, with one `PlayerBattleActor` per side and `GEN_9_DOUBLES`. We copy the validation steps from `BattleBuilder`.

**Detecting results [V]**
- `CobblemonEvents.BATTLE_VICTORY` → `BattleVictoryEvent(battle, winners: List<BattleActor>, losers: List<BattleActor>, wasWildCapture)`
- `BATTLE_FLED` → `BattleFledEvent(battle, player)` (counts as a forfeit)
- `BATTLE_STARTED_PRE` (cancelable): blocks any non-Nexus battle inside the arena
- `BATTLE_FAINTED`, `BATTLE_ENDED` are also available

The host keeps a `matchId → battleId` map and reads the result **only** from these events. The guest's client follows the same battle through Cobblemon's normal client battle packets, builds its own copy of the result and log hash, and reports it on its own (§5.3).

**Entities**: `BattleRegistry.startBattle` works with Pokémon that have no spawned entity (`mapNotNull { it.entity }`) **[V]**. Whether send-out animations need positioned players is **[U]**. That is the first in-game test in Phase 2: put both players on stadium pads and check that Cobblemon spawns the battle Pokémon by itself.

**Disconnects**: `PlayerBattleActor.entity` is `uuid.getPlayer()` and can be null **[V]**. If the guest disconnects, the host ends the battle as a guest forfeit after a grace period. If the host disconnects, the battle dies with the host's game. The backend then counts it as a host loss, unless the guest also stopped sending heartbeats (a network fault, so no result).

---

## 4. Exporting and importing Pokémon data safely

**Serialization APIs**
- `Pokemon.CODEC` (DataFixer-wrapped) **[V]**
- `saveToNBT(RegistryAccess, CompoundTag)` / `loadFromNBT(RegistryAccess, CompoundTag)`, and `saveToJSON` / `loadFromJSON` likewise **[V: javap on 1.8.4, and our `PokemonCodec` compiles against them]**
- `getPersistentData()`, `getOriginalTrainer()`, `getOriginalTrainerType()`, `getCaughtBall()` **[V]**
- `pokemon.clone(registryAccess)` **[V]**

The full serialized form covers species, form, aspects, ability, nature, IVs, EVs, moves and PP, held item, level, friendship, shiny, gender, tera type, and Mega Showdown aspects. We **store the full serialized blob untouched** (so nothing is lost, including data from other mods). We also store a separate **extracted battle profile** used for rule checks and display.

**Snapshot envelope** (Core module)
```
PokemonSnapshot {
  snapshotId, pokemonUuid, ownerMinecraftUuid,
  origin { type: SERVER|SINGLEPLAYER, originId, displayName },
  cobblemonVersion, dataVersion, megaShowdownVersion?,
  payloadFormat: "cobblemon-nbt-v1", payload: <base64 NBT>,
  profile { species, form, level, nature, ability, ivs, evs, moves, heldItem, aspects },
  provenance { ... see PROVENANCE_FIREWALL.md },
  payloadSha256, exportedAt,
  signature? { keyId, alg: Ed25519, sig }    // present only for server-exported snapshots
}
```

**Validation runs in three places**, because no single party is trusted:
1. **At registration (the registering client or ORIGIN server)**: decode, re-extract the profile, legality check, provenance check. Then upload to the backend. The backend stores the snapshot and its hash, checks the server signature if present, and checks provenance anchors.
2. **On the host, at match start**: it fetches *both* teams from the backend by the hashes in the match ticket, re-runs legality and the format rules with its own Cobblemon data, and refuses to start on a mismatch.
3. **On the guest, at match start**: the same checks on both teams. If the host's teams don't match the ticket hashes, the guest's client aborts and reports it.

Steps of the check (Core):
- Decode the payload with the local Cobblemon codec. Unknown species, items or moves are rejected.
- Re-extract the profile and compare it with the declared profile.
- Legality: IVs 0–31, EVs ≤ 252 each and ≤ 510 total, level 1–100, moves in the form's learnset (egg moves included), ability allowed for the form, and items that exist.
- Uniqueness (backend): one live registration per `(originId, pokemonUuid)`. Re-registering *replaces* the old snapshot. The same `pokemonUuid` claimed by two owners without a trade chain is flagged.

**Duplication model.** A registration is a **reference copy, not a transfer**. The Pokémon never leaves its world, and battle results are never written back. Nothing can be duped. The integrity question is *legitimate acquisition*, covered in [PROVENANCE_FIREWALL.md](PROVENANCE_FIREWALL.md) (owner decision: maxed or bred stats are fine, and only origin is policed).

---

## 5. Connectivity proposal (host mode)

### 5.1 Identity without passwords
The backend authenticates Minecraft accounts with the **standard Mojang server-join handshake**: the client calls Mojang's session server `join` with a backend-issued nonce as the server id, and the backend calls `hasJoined(username, nonce)`. A matching result proves account ownership **[U: confirm endpoint behavior at implementation]**. The backend then issues a short-lived session token. No passwords are stored, and no Minecraft server is needed.

### 5.2 Connecting two players (P2P tunnel)
1. The backend acts as the **signaling** channel: both clients exchange ICE candidates through it, over a short-poll or WebSocket endpoint.
2. **ice4j** handles the connection: first a direct UDP hole-punch using public STUN servers; if both routers block that, a **TURN relay**.
3. A reliable stream runs over that path (the Minecraft protocol needs TCP-like delivery). The guest's client runs a local proxy on `127.0.0.1:<random>` and connects the normal Minecraft client to it. The host side forwards to the integrated server's LAN port.
4. The host's arena is opened like "Open to LAN", **online mode on**, but reachable only through the tunnel (not advertised on the LAN). It only accepts the ticketed guest UUID.

**[U]** What share of players need the relay (commonly cited ranges are 10–20%). Relay bandwidth for a battle is small (a few MB), so relay cost is modest, but not zero.

### 5.3 Trusting results when a player hosts
The host runs the engine, so a modified host could fake an outcome. Defenses, in order:
1. **Dual reporting**: both clients send `{matchId, winner, turnCount, battleLogHash}`. Matching reports are accepted. Mismatches are marked *disputed* and don't affect rating.
2. **Team integrity**: both sides verify the teams against the ticket hashes (§4), so the host can't swap in different Pokémon.
3. **Replay verification (spike in Phase 2)**: Showdown battles can be reproduced from the PRNG seed, both teams and the sequence of choices. If Cobblemon lets us set or read the battle seed (**[U]**: `PokemonBattle` in 1.8.4 has no seed accessor, but it does expose `getBattleLog()` and `getShowdownMessages()`; the seed may need to come from Showdown's start messages or a mixin), the guest's client and/or the backend can re-run the battle from the log and confirm it. That would make host cheating detectable, and **ranked could run in host mode**.
4. **Fallback**: if replay verification turns out to be impossible, ranked uses random host assignment, dispute statistics and reputation. The *Hosted Arena* option (§1.2) stays available as the strong fix.
5. **Host assignment**: random for ranked, the challenger's choice for friendly matches.

### 5.4 Participating servers and the Integration API
- **Server registration**: an operator runs `/nexus server register` and gets a one-time code. An admin approves it on the backend, which records the server's Ed25519 **public** key and its trust tier.
- **Signed export**: at the server's Registrar NPC, the ORIGIN role serializes, stamps and signs the player's chosen Pokémon and uploads them. The player battles later from any client.
- **Integration API**: versioned REST + JSON (`POST /v1/snapshots`, `POST /v1/provenance/anchors`, `GET /v1/players/{uuid}/registrations`, `POST /v1/servers/{id}/keys/rotate`) with a published schema, for networks that can't install the mod. We promise nothing about any specific server.

### 5.5 Ratings and matchmaking
**Glicko-2.** It suits sparse, irregular play (rating deviation grows during inactivity, so returning players are matched loosely and then settle quickly), and it can be unit-tested against Glickman's reference example. A queue entry is keyed by format and compatibility fingerprint. The search window starts at ±(100 + RD) and widens every 10 s, up to a cap. Ratings are computed on the backend from accepted (non-disputed) results only.

### 5.6 Backend platform (decision D5, needed by Phase 3)
Recommendation: a serverless platform with a free tier and an SQL database. The backend only does HTTP, storage, Glicko-2 math and signaling. It never needs Cobblemon data, since legality runs on clients. A Java backend on a small VM is the alternative if you prefer one language. Phases 1–2 don't need any backend.

---

## 6. Mega Showdown integration proposal

What its documentation shows **[V from wiki, not source]**:
- Mega state is a Cobblemon **aspect**: `mega_evolution=mega` / `mega_evolution=none`.
- Mega stones are held items with a Showdown `megaStone` map (for example `{"Slowbro": "Slowbro-Mega"}`), defined in datapack JSON `data/<ns>/mega_showdown/mega/<stone>.json`.
- Gimmick-enabling items (`mega_bracelet`, `z_ring`, `tera_orb`, `dynamax_band`, `omni_ring`) are item tags and can sit in Accessories slots.

**[U]** How the in-battle trigger works (Showdown `mega` choice vs custom packets), and whether the Mega Bracelet is checked from the *player's* inventory or Accessories slot. This matters: in the arena, the player's inventory is the arena's, not their origin world's.

**Plan**
1. `compat/mega` loads only when `FabricLoader.isModLoaded("mega_showdown")`. Base Cobblemon behavior is unchanged when it is missing. Mega formats are only offered when both fingerprints include Mega Showdown.
2. Snapshots keep the held mega stone and the aspects untouched (the full-blob design already does this). When the battle team is built, `mega_evolution` is reset to `none`: battles start in base form.
3. Formats get `megaPolicy: BANNED | ALLOWED | REQUIRED_ITEM` and `allowedGimmicks: [mega, z, tera, dynamax]`. On a Mega-disabled format, mega stones are removed from the battle copy, or the team is rejected, depending on the format.
4. In a Mega-enabled battle, the arena gives each player a **temporary, non-droppable Mega Bracelet** in the gimmick slot, if MS checks the player. Simple here, because the arena is a throwaway world.
5. First Phase 6 task: read the MS source (`common/`) to confirm items 1–4 above. Only its public behavior is used, and none of its code is copied (license).

---

## 7. Phased roadmap (host mode, with exit criteria)

| Phase | Deliverable | Done when (tested in game) |
|---|---|---|
| **0** | This investigation, Gradle skeleton, Core unit tests | `gradlew test` passes, and the mod loads in a dev client with Cobblemon 1.8.4 |
| **1 Foundation** | Mod init, Registrar NPC (Cobblemon NPC entity + datapack NPC class, placeable in any world), server-side chest-style menu with all 8 entries, local player identity, **registration + provenance stamps** into a local file-backed `NexusBackend` (🧪 local stand-in) | Right-click the NPC → the menu opens. Registering a caught Pokémon shows it with verdict `CAPTURE`. A `/pokegive` Pokémon shows `ADMIN_CREATED`. Both survive a restart. |
| **2 Actual battles (LAN)** | Arena world creation and cleanup, stadium layout, host/guest roles over **plain LAN**, snapshot → `PartyStore`, `pvp1v1` with `cloneParties`, doubles through `startBattle`, result capture, dual result reporting, disconnect handling. **Spike: battle seed and replay verification.** | Two dev clients on one PC battle using registered teams. Neither player's real save changes. Both report the same result. Killing the host mid-battle leaves both real saves untouched. |
| **3 Friends + network** | Backend v1 (Mojang-handshake auth, accounts, friends, snapshot registry, signaling), **P2P tunnel** (ice4j, STUN, TURN), friend requests, direct challenges, private matches | Two players on different home networks add each other as friends and battle in host mode |
| **4 Competitive** | Format registry from JSON config, rule validation, Glicko-2 on the backend, ranked and casual queues with fingerprint matching, leaderboards, history, dispute handling | Queued players are matched by rating, and ratings update only from agreed results |
| **5 Universal** | ORIGIN role on dedicated servers, server keys, signed export, provenance anchoring, Integration API spec, replay verification in production (if the spike succeeded) | A Pokémon caught on server A is battled in host mode against a singleplayer player while server A is offline |
| **6 Mega** | `compat/mega` as in §6 | Mega Evolution works in a Mega format, and is blocked in a no-Mega format |
| **7 Expansion** | Spectators (extra guests in the arena), tournaments, seasons, custom stadium schematics | — |

---

## 8. Limitations and risks

| # | Risk | Severity | Mitigation |
|---|---|---|---|
| R1 | **Host controls the battle engine** and could fake results | High | Dual reporting, team-hash checks, replay verification (spike in Phase 2), random host for ranked, Hosted Arena fallback |
| R2 | Singleplayer provenance can be forged by a determined NBT editor | Medium, inherent | Provenance firewall layers, anchoring, anomaly flags (see PROVENANCE_FIREWALL.md) |
| R3 | A malicious server operator can sign fabricated Pokémon | Medium | Server approval, revocable keys, per-server anomaly statistics |
| R4 | **Battle Nexus is required on every client** (no vanilla-Cobblemon guests) | Medium | One jar, no extra libraries beyond what's bundled. Clear install docs. |
| R5 | NAT traversal fails for some players | Medium | TURN relay fallback (bandwidth cost). Measured in Phase 3. |
| R6 | Mod-set mismatches block connections | Medium | Compatibility fingerprint in matchmaking, clear error messages |
| R7 | Host's PC performance or network affects both players | Low–Medium | Pick the host with the better connection (casual). Heartbeats. A host drop counts as a host loss. |
| R8 | Backend free-tier limits and running costs | Low at small scale | Lean API. Platform choice D5. |
| R9 | Mega Showdown license restricts redistribution | Medium | Ask the author for permission before public release |
| R10 | Major servers may forbid integration | Certain for some | Publish the Integration API. Never claim support without an agreement. |
| R11 | Internal Cobblemon APIs change between releases | Medium | All Cobblemon calls go through one adapter package |
| R12 | A few items above are still **[U]** (battle seed, send-out positioning, Mojang handshake details, Mega trigger) | — | Each is scheduled in the phase that needs it. All compile-time unknowns were settled in Phase 0. |

Sources:
[Cobblemon source (GitLab)](https://gitlab.com/cable-mc/cobblemon) ·
[Cobblemon versions (Modrinth)](https://modrinth.com/mod/cobblemon/versions) ·
[Cobblemon 1.8.4 on CurseForge](https://www.curseforge.com/minecraft/mc-mods/cobblemon/files/all?page=1&pageSize=20&version=1.21.1) ·
[Mega Showdown (Modrinth)](https://modrinth.com/mod/cobblemon-mega-showdown) ·
[Mega Showdown source and wiki](https://github.com/yajatkaul/CobblemonMegaShowdown/wiki) ·
[Mega Showdown license](https://github.com/yajatkaul/CobblemonMegaShowdown/blob/main/LICENSE.md)
