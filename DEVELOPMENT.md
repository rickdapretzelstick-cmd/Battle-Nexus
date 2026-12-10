# Cobblemon Battle Nexus — DEVELOPMENT.md

Last updated: 2026-12-10 · Current phase: **Phases 2–7 built and tested headless (unit tests + GameTests). Waiting on user-side checks: two real clients, a dedicated server, Mega Showdown, and the Oracle server setup (deploy/oracle/ORACLE_SETUP.md).** · Architecture: **host mode** (decided 2026-12-06)
Design references: [docs/TECHNICAL_INVESTIGATION.md](docs/TECHNICAL_INVESTIGATION.md) · [docs/PROVENANCE_FIREWALL.md](docs/PROVENANCE_FIREWALL.md)

## Architecture in one paragraph
No Minecraft server is hosted. When two players battle, one player's game (the **host**) runs the battle in its own **arena dimension** (`battle_nexus:arena`). The other player (the **guest**) joins the host's world over LAN or through an address the host shares. A real Cobblemon battle runs there, using clones rebuilt from registered snapshots. Both clients then replay the Showdown input log and check that it gives the same result. A small **Nexus Backend** handles Mojang-verified accounts, friends, the snapshot registry with provenance anchors, matchmaking, signaling, result reports, Glicko-2 ratings, tournaments, seasons and disputes. The reference backend is a plain Java service; the hosting platform is decision D5. Battle Nexus is required on every player's client.

## Status legend
- ✅ **Fully implemented**: built, unit-tested where possible, and verified in game. A GameTest counts: it is a real headless server running Cobblemon 1.8.4 with mock players.
- 🟡 **Partially implemented**: code exists, but some behavior is missing or still needs a check with a real client or server
- 🧪 **Mocked**: a stand-in that is clearly labeled and **not** the real behavior
- ⬜ **Not yet implemented**
- ⛔ **Technically blocked**: cannot be done as specified. See the reason.

## Target stack
| Item | Version | Verified |
|---|---|---|
| Minecraft | 1.21.1 | yes |
| Java | 21 (Temurin 21.0.12) | yes |
| Cobblemon | 1.8.4 | compiles, runs in the dev client, battles run in GameTests |
| Fabric Loader / API | 0.20.1 / 0.116.19+1.21.1 | runs |
| Build | Gradle 9.8.2 (wrapper) · Loom 1.17.21 · Kotlin Gradle plugin 2.2.20 (only to remap Cobblemon's metadata) | builds |
| Mega Showdown (optional) | mod id `mega_showdown` | gate written and tested headless; **not run with the real mod** |
| Backend | Java 21, JDK `HttpServer`, JSON file store (`:backend`) | 20 tests |

## Modules
- `core`: plain Java, no Minecraft. It holds the models, provenance, legality, Glicko-2, the seed protocol, format clauses, brackets, Ed25519, the JSON format, and the API client (`NexusApiClient`). It is bundled into the mod jar.
- `fabric`: the mod. Its packages are registrar, menu, registration, provenance, arena, match, history, net, client, compat, config and command.
- `backend`: the reference Nexus Backend: `BackendService`, `IntegrityService`, `CompetitionService`, `AdminService`, `HttpTransport` and `BackendMain`.

## Feature status
| Phase | Feature | Status | Notes |
|---|---|---|---|
| 0 | Investigation, multi-project build, mod loads with Cobblemon 1.8.4 | ✅ | |
| 0 | Core: snapshot hashing, provenance verdicts, legality, Glicko-2, JSON | ✅ | Unit tests (see below). Glicko-2 matches Glickman's reference example. |
| 1 | `PokemonCodec`, `ProfileExtractor`, Cobblemon `SpeciesData` | ✅ | GameTests |
| 1 | Provenance: UNKNOWN when gained with no source; ADMIN_CREATED when gained during a command | ✅ | GameTests. The client check passed 2026-12-06 (`/pokegive`). |
| 1 | Provenance: capture, starter, hatch, fossil, trade and evolution stamps | 🟡 | Subscribed and compiled. **Not yet observed** with a real catch, hatch or trade. |
| 1 | Provenance: `/pokespawn` taint and the legacy sweep on join | 🟡 | Written; not observed in game |
| 1 | Registration service (ownership, re-encode, verdict, legality, store) | ✅ | GameTests plus the client check |
| 1 | Registrar NPC: right-click opens the menu | ✅ | Client, confirmed by the user 2026-12-06. A GameTest checks it opens once per click and never from the off-hand. |
| 1 | Menus: Main, Registered Pokémon, Register from party, Battle Rules, Challenge, History | ✅ | Client 2026-12-06 for the Phase 1 screens. **2026-12-07:** the four online entries now say which `/nexusonline` command to use instead of "planned for Phase N". The sword-tooltip fix still needs a client relaunch. |
| 1 | Local registration storage (`LocalFileBackend`) | 🟡 | Still the local store for the host. It is no longer the only store: with `uploadRegistrations` on, every stored registration is also uploaded to the backend, which anchors its provenance chain. |
| 2 | Arena as its own dimension (`battle_nexus:arena`), players sent there and back | ✅ | GameTest `arenaIsItsOwnDimensionAndPlayersGoHome`. Return points survive a disconnect. Arena chunks are force-loaded during a match. |
| 2 | Challenge, team pick, host-side team check, real Cobblemon battle from snapshot clones | ✅ | GameTests `hostChecksEveryTeamMember`, `fullMatchIsPlayedRecordedAndVerified`, `cannotStartWithAnIllegalTeamSize` |
| 2 | Singles and doubles (1 player per side) | ✅ | Doubles use `GEN_9_DOUBLES` through `BattleRegistry.startBattle` |
| 2 | Forfeit when a player leaves mid-battle | ✅ | GameTest `leavingMidBattleForfeits` |
| 2 | Seed check: commit-reveal seed, the input log is replayed and must match | ✅ | `SeedProtocolTest` (8) plus the full-match GameTest. **Fixed 2026-12-07:** Showdown's `inputLog` keeps only `formatid` + seed in `>start`, so the stored log now keeps the original `>start` line. Without that, any match with non-default rules (e.g. ranked clauses) failed the replay. |
| 2 | Battle history (`/nexus history`, menu, `/nexuslog` on the client) | ✅ | GameTest (full match). The client `/nexuslog` view is not yet checked with two clients. |
| 2 | Two real clients battling in one world | 🟡 | All the logic is covered headless. **Needs a user check** (check D below covers it through the online flow). |
| 3 | **Battle Nexus screen** (press **N**): Play, Team, Rankings, History tabs | ✅ (renders) / 🟡 (every button) | Added 2026-12-07 and replaces the chest menus for players who have the mod; those without it still get the chests. Seen in game 2026-12-07: tabs, friends list, match card, ranked card, add friend, status bar. Team tab: register from party, remove, verdict colours. **Not yet clicked through in game:** Team, Rankings and History. |
| 3 | **Team picker screen** (opens by itself when a match starts) | ✅ (headless) / 🟡 (in game) | Unusable Pokémon are greyed out with the reasons. Ready needs a legal team size. The pick goes through the host's checks: GameTest `onlineMatchWaitsForTheOpponentThenStarts` calls the same `NexusUi.pickTeam`. |
| 3 | **Two-click flow:** invite → accept, then everything is automatic | 🟡 | After Accept: the inviter's world opens to the relay, the invitee's game saves and joins it, both ask the world to start, pickers open, and after the battle the visitor goes home (6 s) and the host closes the relay (20 s). Seen in game 2026-12-07: auto login, auto host and auto join firing. The join then failed (fixed below). **Not yet seen end to end.** If the opponent calls it off, the other side notices within about 6 s and stops hosting or goes home. A visitor who can't reach the host goes home after 30 s. |
| 3 | **Online-only hosting** (no LAN) | ✅ | The world listens on 127.0.0.1 only, through a mixin (`IntegratedServerMixin`). There is no LAN broadcast and no "Open to LAN" step, and cheats stay off for visitors. The window title says "Battle Nexus (hosting online)". Verified in game 2026-12-07: the listener was on 127.0.0.1 only. |
| 3 | **Visitor mode:** a guest cannot change the host's world or get a starter | ✅ (headless) | Visitors (players who came in through the relay) cannot break, place, use blocks, items or entities, or attack. They can't choose a starter (cancelled, and the prompt is locked while they visit), can't send out Pokémon outside a match, and can't register Pokémon in the host's world. They are kept in a walled lobby in the arena dimension, in adventure mode. GameTests `visitorCannotChangeTheHostsWorld` and `visitorIsKeptInTheArenaLobby`. |
| 3 | Backend v1: Mojang-verified login, sessions, presence | ✅ (backend) / 🟡 (client) | Backend tests cover login through a `JoinServer` verifier, plus dev-offline mode. The client side (`/nexusonline login` → authlib `joinServer`) is **not yet run against a real Mojang session**. |
| 3 | Friends: request, accept, remove | ✅ (backend) / 🟡 (client) | `BackendServiceTest`, `ApiClientTest` |
| 3 | Challenges and signaling | ✅ (backend) / 🟡 (client) | The relay invite goes through backend signaling. Both games send `StartOnlineMatch` with the same id, naming each other. A request that arrives before the opponent is in the world waits (up to 5 min) instead of failing. GameTests `onlineMatchNeedsBothPlayersToAgree`, `onlineMatchWaitsForTheOpponentThenStarts`. |
| 3 | Reaching a host behind NAT: Nexus relay | ✅ (sockets) / 🟡 (in game) | The backend runs a TCP relay (`RelayServer`, port 8788). The host parks an outbound connection there; the guest's local proxy on 127.0.0.1 carries the game connection through it. Neither side needs an open port. The Minecraft connection inside stays the game's own (encrypted and Mojang-verified). **Fixed 2026-12-07:** a dead parked socket (from a closed game) could be paired with the guest, giving "Connection closed during protocol change". The host now answers `READY` once it has reached its own world, and the relay tries the next parked host if one does not answer within 5 s. `RelayTest` (5) includes `aDeadParkedHostDoesNotSwallowTheGuest`. |
| 3 | Direct P2P (UDP hole punching, ICE) | ⛔ | Minecraft Java connects over TCP, and TCP hole punching is unreliable behind common routers. The relay is the dependable path. |
| 4 | Formats and rules: ranked strictness, Species and Item Clause, Sleep Clause Mod | ✅ | `FormatClausesTest` plus GameTest `rankedMatchUsesClausesAndShowdownAcceptsThem` (Showdown accepts the ruleset and the replay matches) |
| 4 | Glicko-2 ratings, 7-day rating periods, inactivity RD growth, leaderboards (rating − 2·RD) | ✅ (backend) | `BackendServiceTest` |
| 4 | Result reports, confirmation by both players, disputes | ✅ (backend) | Results agree → confirmed and rated. They differ → disputed and wait for an admin. The client reports only after its seed check passed. |
| 5 | Provenance anchoring: an upload must extend the anchored chain | ✅ (backend) | `CompetitionAndIntegrityTest`. A different or older history gets 409. |
| 5 | ORIGIN servers: Ed25519 attestations on entries the server created | ✅ (headless) / 🟡 (real dedicated server) | GameTest `originServerSignsItsOwnEntriesAndRegistrationCarriesThem`. The key is in `config/battle_nexus_origin_key.json`. The backend trusts a key only after an admin adds it. **Not yet run on a real dedicated server.** |
| 5 | Signed registration export, plus public verify / player / match endpoints (Integration API) | ✅ (backend) | `/v1/registrations/export`, `/v1/public/*`. Exports are marked `superseded` once the chain moves on. |
| 5 | Cryptographically *proven* singleplayer provenance | ⛔ | The player controls the save and the mod's local key. Alternative: firewall layers + anchoring + ORIGIN attestations. |
| 5 | Servers that install nothing | ⛔ | Their data cannot be reached. Alternative: the public Integration API. |
| 5 | Vanilla clients without Battle Nexus | ⛔ (by design) | |
| 6 | Mega Showdown gate | 🟡 | `Integrations` refuses Mega Showdown items or `mega_evolution=mega` unless the host **and** both players have the mod (from `ClientHello`). GameTest `megaShowdownItemsNeedTheModEverywhere`. **Not tested with the real mod installed**; that includes whether `mega_evolution` needs resetting when a team is built. |
| 7 | Spectating (`/nexus spectate <player>`) using Cobblemon's spectator overlay | ✅ (headless) / 🟡 (client UI) | Checked inside the full-match GameTest. Players in the match are refused. Respects Cobblemon's `allowSpectating`. |
| 7 | Tournaments (single elimination, rating seeds, byes, auto-advance) | ✅ (backend) / 🟡 (in game) | `BracketTest` plus `CompetitionAndIntegrityTest`. Games are arranged as tournament-tagged challenges and are unrated. A draw is replayed. In game (2026-12-07): `/nexusonline tournament [show|join|leave|start <id>]` and `tournament create <maxPlayers> <format> <name>`, plus a menu entry. Pairings arrive as normal matches labelled "Tournament". |
| 7 | Seasons (archive plus soft reset) | ✅ (backend) / 🟡 (in game) | Admin `POST /v1/admin/season/roll`. Ratings move halfway to 1500, RD ≥ 200. In game: `/nexusonline season [n]`, plus a menu entry. |
| — | Admin API (disputes, resolve, season roll, trust or untrust origin keys) | ✅ (backend) | Needs `--admin-token` or `NEXUS_ADMIN_TOKEN`; without one it is disabled. The token is compared in constant time. |
| — | Backend deployment | 🟡 | Oracle kit in `deploy/oracle/` (see D5). The API runs on 127.0.0.1:8787 behind Caddy (HTTPS, free certificate via sslip.io); the relay is raw TCP 8788. Data in `/var/lib/nexus`, admin token in `/etc/nexus/env` (made once, kept across updates). **Not run yet:** needs the user to create the Oracle account and instance (`setup.sh` was not executed here; no bash on this PC). `backend/Dockerfile` remains for other hosts. |
| — | Dev-only: opened world without Mojang verification | ✅ | With `devOffline: true`, an opened world accepts dev clients that have no real session. Off by default, with a warning in the log. Never affects normal play. |
| 4 | **Rank tiers named after Minecraft materials** | ✅ (core + backend) / 🟡 (screens in game) | Approved and built 2026-12-07. The tiers come from the conservative rating (rating − 2·deviation), so every new player starts at Wood. **Unranked** (crafting table) until 5 rated games. Wood <1000 (oak planks), Stone 1000 (cobblestone), Copper 1200 (copper ingot), Iron 1350, Gold 1500, Emerald 1650, Diamond 1800, Netherite 1950+ (shows the rating itself). Stone to Diamond have divisions III/II/I. Promotion is immediate; demotion needs 25 points below the rung's line; ranks change only after games, so being away never demotes. At season end every player gets a badge with their best rung, and the top 10 placed players per format get a **Nether Star**. Ranks then follow the softly reset ratings (about one tier down), and placement carries across seasons. The backend is the only source: ranks appear in `/v1/me`, leaderboards and every challenge/pairing (`fromRank`/`toRank`). In game: your rank on the Ranked card and Rankings tab, a rank column on the ladder, the inviter's icon on invites, both icons on the team picker, and "New rank: …" in chat after a confirmed game. Tests: `RankTiersTest` (4), `RanksAndMatchmakingTest` (placement, ladder and pairings, season badges and Nether Stars). |
| 4 | **Matchmaker** | ✅ (backend) / 🟡 (in game) | Runs every second on the backend (and on each queue call). Pairs longest-waiting first, each with the closest rating within 100 + 10/s waited + ½·(higher deviation − 100). No immediate rematch unless someone waited 60 s. Two players who both can't host are never paired. Host: whoever is in their own world (from presence, sent on every world join and leave); if both are, whoever hosted less recently. Tests in `RanksAndMatchmakingTest`. |
| 4 | **No-shows and time limits** | ✅ (backend + host world) / 🟡 (in game) | The backend judges arrival from the relay's own observations, so neither game can frame the other. The host has 90 s to open their world, then the guest 90 s to come through the relay. A guest who came but found no live host puts the blame on the host. Team pick: 90 s on the host world (countdown on the picker), then the match is called off and the player who didn't pick is named. That counts when that player's own game reports it, or when both games agree. Calling off a live ranked match counts against the caller, unless the relay already shows the other player is late. Penalty: 2, then 5, then 15 min queue cooldown (24 h window). The 3rd no-show in a day also counts as a loss for that player only. Friendly and tournament matches have no penalties. Tests: `RanksAndMatchmakingTest` (9 no-show cases), GameTest `playerWhoDoesNotPickInTimeIsNamed`. |
| 3 | **Offline AI practice battles** (Practice tab, or `/nexus practice`) | ✅ | Added 2026-12-09. **Confirmed in game by the user 2026-12-09.** 12 premade trainers in `PracticeTeams`, three per difficulty: **Rookie** (random moves, three unevolved Pokémon, level 30), **Ace Trainer** (Cobblemon `StrongBattleAI` skill 2, four evolved Pokémon, level 50), **Gym Leader** (skill 4, six trained Pokémon with items, themed Fire/Water/Steel, level 75), **Champion** (skill 5, competitive teams, perfect IVs, level 100). Options: singles/doubles; Level 50 (default) / Level 100 / levels as they are. The player fights with healed **copies** of their party (nothing they own changes, no experience), in the host's arena, against the trainer as a Cobblemon NPC on the far pad (own NPC class `battle_nexus:practice_trainer`); everyone goes home 4 s after the end and the NPC is removed. No backend needed; results are never reported and never touch ratings. Refused for visitors, during a Nexus match or another battle. **Fixed 2026-12-09 (found by the GameTest):** an AI actor without an entity never gets its lead put in, so Cobblemon never asks it for a move and the battle hangs on turn 1; the trainer is now NPC-backed. Tests: GameTests `everyPracticeTeamBuilds` (every species, move, item and level), `practiceBattleIsPlayedAndPlayerGoesHome` (a full win, return home, NPC removed, own Pokémon untouched), `championAiPlaysTurnsWithItems`, `championDoublesStartsAndGivingUpSendsHome`. |
| 3a | **Lockstep battles, phase 0: determinism** (`docs/LOCKSTEP_PLAN.md`) | ✅ (headless) | 2026-12-09: **go.** Two separate battles (player on side 1 vs `RemoteBattleActor` in one, mirrored in the other), opponent team sent through `Pokemon.saveToJSON`/`loadFromJSON`, same seed and choices: identical Showdown logs over 5 turns with damage rolls, Life Orb, Leftovers, sandstorm, a secondary-effect stat drop, faints and forced switches. A second seed gives a different battle. Found and fixed on the way: an opponent that answers instantly from side 1 makes Cobblemon clear side 2's request (turn-1 hang), so `fabric/lockstep/RemoteBattleActor` waits for its choice like a player. Comparison ignores display names and Pokémon UUIDs (renumbered by first appearance), so choices must name Pokémon by slot. Next: phase 1 (two battles fed by each other's choices through a protocol). |
| 3b | **Lockstep battles, phase 1: protocol** | ✅ (headless) | 2026-12-09. `core/lockstep/LockstepPeer` (transport-free): hello with team + ruleset fingerprint, commit-reveal seed, every move committed before it is revealed and revealed only once the other side has nothing hidden to change (60-tick fallback), state hash on every move, result exchange, abort. 13 unit tests (`LockstepPeerTest`), including a changed move, a changed seed reveal, different mods, wrong player. Minecraft side in `fabric/lockstep/`: `LockstepService` (one session per player, `start(player, matchId, opponent, rules, send)` + `receive(...)`), `LockstepBattle` (arena pad, opponent NPC, Cobblemon battle, choice relay, desync check, result compare, return home), `ChoiceCodec` (switches by team slot), `BattleStateHash`, and `BattleActorMixin` (sees a player's move before Cobblemon may dispatch and clear it). GameTests: a full battle between two sessions linked only by delayed messages ends with the same winner, the same final state and identical Showdown logs, and both players go home; a changed move voids it on both sides; a team shown in a different order is caught as a desync at the first move. **Not yet:** a real transport between two computers (phase 2+), UI to start one, reconnect, turn timer, provenance checks on the received team. |
| 3c | **Serverless, phase 2: finding each other on the BitTorrent DHT** (`docs/SERVERLESS_PLAN.md`) | 🧪 | 2026-12-10. `core/dht/`: `Bencode`, `DhtClient` (own minimal Mainline DHT client: KRPC ping/get_peers/announce_peer, iterative lookup with 8 in flight, read-only node per BEP 43, announce with implied_port so the NAT-mapped port is stored, learns its public address from BEP 42 "ip", non-DHT datagrams on the same socket go to the game for hole punching later), `Rendezvous` (queue key = SHA-1 of format + version fingerprint + 10-minute window). 12 unit tests on a private localhost DHT. **Real public DHT: 3/3 runs, the second client found the first 1.4–3.0 s after a 3.8–4.6 s announce.** **Not yet:** used by the mod (no queue button calls it), hole punching and relay (phase 3), identity binding (phase 4). |
| 3d | **Serverless, phase 3: direct connection, encryption, relay** | ✅ (headless) | 2026-12-10. `core/net/PeerConnection`: both sides send HELLO to each other's DHT-seen address at once (UDP hole punching); after 3 s with no direct path, HELLOs also go through a relay and the first path that completes wins. Ephemeral X25519 keys, then AES-256-GCM with per-direction nonces; altered packets are dropped and resent. Messages split into 1000-byte fragments, window 64, cumulative + 64-bit selective acks, resend with backoff (max 1 s), delivered whole and in order (tested up to 150 KB). Pings every 1 s keep NAT mappings; if the direct path is silent 4 s the connection moves to the relay without losing anything in flight; 20 s of silence closes it. `PeerMux` shares one socket (the DHT's, via `DhtClient.datagrams()`) between connections and an optional `RelayNode` (volunteer: pairs two addresses per pair id, ignores a third, 4 MB cap per pair, 256 pairs, idle ends expire; forwards ciphertext only). 10 unit tests (`PeerConnectionTest`) on real loopback UDP, through software home routers (`EmulatedNat`: cone punches through, symmetric falls back to the relay), 36% packet loss with duplicates, bit-flipped packets, a firewalled path, a path that dies mid-battle, no route at all, close, relay limits. GameTests: `lockstepBattleIsPlayedOverUdp` (a whole phase 1 battle with every message over UDP, direct, relay unused) and `lockstepBattleMovesToTheRelayWhenThereIsNoDirectPath`. **Not yet:** keys bound to Minecraft accounts (phase 4; until then someone in the middle could swap keys), relay discovery on the DHT and deciding who volunteers, wiring the queue button to DHT, connection and lockstep, a test between two real PCs on different networks. |
| 3e | **Serverless, phase 4: accounts, signed results, ratings from the DHT** | ✅ (headless) | 2026-12-10. **Identity = Mojang player certificates** (the RSA chat-signing key Mojang issues every account, signed by Mojang over uuid + expiry + key; see D5 and `docs/SERVERLESS_PLAN.md`). `core/identity/`: `PlayerCertificate` (Mojang's exact signed payload, checked against Minecraft's own `ProfilePublicKey.Data#signedPayload` bytecode), `MojangTrust` (Mojang key list or Minecraft's validator; never "accept all"), `AccountBinding` (each side signs the encrypted session transcript; a man in the middle, a forged or expired certificate, someone else's certificate, the wrong opponent are all refused, and the refusal is sent back). `core/receipt/`: `MatchReceipt` (both accounts, certificates, install keys, winner, turns, final state, end time; both sign; verifies offline), `ReceiptExchange` (side 1 proposes, side 2 checks every field against its own game and a 10-minute clock window, then countersigns), `RatingReplay` (verifies, one receipt per match, fixed order, Glicko-2: same numbers for anyone). DHT: BEP 44 immutable and mutable items in `DhtClient` (both asking and answering; nodes refuse bad signatures and older sequence numbers), `NexusRecords` (receipts as chunked blobs, each player's record = mutable item under their install key). `fabric/p2p/`: `NetMatch` (connect → prove accounts → lockstep battle with the proven account → both sign), `MinecraftIdentity` + `ClientIdentity` (real profile key from the client, Mojang keys from the server, install key in config). Unit tests: `AccountBindingTest` 8, `ReceiptTest` 7, `NexusRecordsTest` 5, plus `DhtClientTest` regression. GameTests: `twoGamesMeetProveAccountsBattleAndPublishASignedResult` (queue on a private DHT, UDP over the DHT's own socket, accounts, battle, receipt, records, a third client rebuilds identical ratings from the DHT) and `aForgedAccountNeverGetsABattle`. Tests use a test authority in Mojang's place (mock players have no Mojang accounts); the internet-only test confirms Mojang's real key list parses (2 keys today). **Fixed on the way:** on Windows, replying to a closed port reset the next UDP receive and the receive loops stopped for good (DHT nodes and players went deaf); a remote move arriving before Cobblemon advanced its turn counter looked like a desync (now a mismatch must last 3 s). **Not yet:** a real client's Mojang certificate (user check), a queue button that runs all this, republishing records every ~hour, relay discovery. |
| 3f | **Find Match (serverless queue) + public ladder (phase 5)** | ✅ (headless) / 🧪 in game | 2026-12-10. **N screen → Find Match tab**, built from the UI mockup (`docs/ui/find-match-mockup.webp`; positions and colours measured from its pixels, mapped onto the panel at any GUI scale; the whole frame — title, tabs, close, status bar — follows it). Tab: Singles/Doubles ⟳, Level ⟳, **Find a match** / Stop searching, 4-step tracker (Connecting → Accounts proven → Battle → Signing result), opponent line, *your results* (rating ±, W/L from the receipts on this computer, your party), *ladder* top 5 from the published ladder with a "Full ladder on the web" link. Flow: client gets the account's Mojang certificate (private key stays on this PC) → `p2p/Matchmaker` in your own world: every few seconds announce + look up the 10-minute queue key for the format and mod version on the DHT, pair by a shared sort (no coordinator), `NetMatch` (accounts → battle → both sign), save to `config/battle_nexus/receipts_<uuid>.json`, publish receipt + record + `PlayerIndex` entry, republish every 45 min. Per-account install keys (`config/battle_nexus/install_key_<uuid>.json`). **Ladder:** `core/crawler/Crawler` walks the DHT from the index and its archive through receipts to opponents, keeps receipts both accounts signed (a hidden loss still counts via the winner's record; forged ones are rejected), keeps a permanent archive, replays Glicko-2 per format, flags players with ≥60% of ≥10 games against one opponent, writes `leaderboard/*.json` + a static `index.html`. `.github/workflows/leaderboard.yml` runs it hourly and publishes to `gh-pages`. `PlayerIndex`: 64 BEP 44 slots with a public shared key (anyone can write; entries are only pointers to signed data). Tests: `CrawlerTest` 4, GameTests `twoPlayersPressFindMatchMeetPlayAndPublish` (both press Find on a private DHT → pair → battle → receipts → published → crawler ladder of 2), `pairingIsTheSameFromEverySide`. `:core:crawl` also ran against the public DHT (empty ladder, as no one has published yet). **Not yet:** relay discovery (symmetric NATs can't meet), seeing the tab and a real match with a real Mojang account (user check), the workflow running on GitHub (needs the repo pushed and Pages turned on). |
| 3g | **Relay discovery (volunteer relays on the DHT)** | ✅ (headless) | 2026-12-10. For players whose routers won't let them reach each other. With `relayForOthers` on (default; `config/battle_nexus.json`), a game using Find Match answers DHT queries like a normal BitTorrent node; once ≥3 nodes it never wrote to have queried it (`DhtClient.strangersHeardFrom`: proof its port is open to strangers) it lists itself under the hour's relay key every 10 minutes and forwards encrypted packets (`RelayNode`, at most 32 pairs × 4 MB; it can't read or change them). Games behind a closed NAT never list themselves. Both players of a match look up the relay list (this hour + last) and pick the same relay without talking (lowest hash with the match id, never one of the two players); `PeerConnection` moves to it if the direct path fails. Code: `core/dht/Relays`, `fabric/p2p/NexusNode`, `Matchmaker`. Tests: `RelaysTest` 3 (only unprompted queries count; read-only players never claim it; both players pick the same relay), GameTest `findMatchGoesThroughAVolunteerRelayWhenPlayersCantReachEachOther` (players' direct packets dropped; the match runs through a relay found on the DHT and is published). **Not verified:** real routers (needs players on different networks). |

## API discoveries
Cobblemon facts were checked with javap against the 1.8.4 release jar.
- `BattleBuilder` is a Kotlin `object` (`BattleBuilder.INSTANCE`). `pvp1v1(..., cloneParties, healFirst, partyAccessor)` lets us inject a `PartyStore`. `pvp2v2` is 4-player multi, not doubles. For doubles use `BattleRegistry.startBattle(format, side, side, bool)`.
- `BattleFormat(mod, BattleType, Set<String> ruleSet, gen, adjustLevel)`. **The `ruleSet` is sent to Showdown as `ruleset`** (`toFormatJSON`), so clauses such as "Sleep Clause Mod" really apply.
- **Showdown's `Battle.inputLog` keeps only `formatid` + seed in its `>start` line, not the format object.** Replaying it as-is loses the rules. Keep the original `>start` line (`ShowdownBridge.START_LINES`).
- `PokemonBattle` has no seed accessor. The seed is set through our commit-reveal and passed in `>start`.
- `SpectateBattleHandler.INSTANCE.spectateBattle(target, spectator)`: **the target comes first**. It is gated by `Cobblemon.config.getAllowSpectating()`.
- authlib: `MinecraftSessionService.joinServer(UUID profileId, String accessToken, String serverId)`. The backend checks the same `serverId` with Mojang's `hasJoined`.
- Subscribing to Cobblemon events from Java: pass a typed `Consumer` variable, because a lambda is ambiguous with the Kotlin `Function1` overload.
- Cobblemon 1.8.4 bundles Fabric Language Kotlin (Kotlin 2.2.20).
- Mega Showdown: mod id `mega_showdown`. Mega state is the aspect `mega_evolution=mega|none`. Stones are datapack-defined.

## Build gotchas (found the hard way)
- **Loom 1.18+ requires a Java 25 JVM to run Gradle.** We pin Loom 1.17.21.
- **Apply the Kotlin Gradle plugin** even though our code is Java. Otherwise Cobblemon crashes in dev (`ClassNotFoundException: net.minecraft.class_2960`). After changing it, delete `.gradle/loom-cache/remapped_mods`.
- **Dev server runs need ICU4J 71.1** (`gametestRuntimeOnly`). 73.2 is stripped by Loom. Still unknown: whether a real dedicated server with Cobblemon has the same gap. Check it during the ORIGIN server test.
- **BOMs break things.** PowerShell 5.1 `Set-Content -Encoding utf8` writes a BOM. Write with `UTF8Encoding($false)`. Separately, PowerShell 5.1's `Get-Content` *displays* UTF-8 files as mojibake (`Ã©`) even when the file is fine: check with ripgrep, not by eye.
- **GameTests and dimensions:** the arena dimension needs a mixin so the GameTest server creates it. Arena chunks must be force-loaded, or entities in the arena never tick.
- **GameTest failures:** throw `GameTestAssertException`, not `AssertionError`, or the failure aborts the run instead of failing the test. The message is only in `fabric/build/gametest/junit.xml`; the console just says "failed".
- **GameTest timing:** the GameTest server runs uncapped, so a full Showdown battle needs a long timeout (`timeoutTicks = 30000`).
- Gradle's "Deprecated Gradle features… incompatible with Gradle 10" warning comes from the Loom and Kotlin plugins. It is harmless on Gradle 9.

## Known issues and limits
- The relay carries all match traffic through the backend's machine. Bandwidth is small (one Minecraft connection per match), but it is the backend operator's bandwidth.
- The dev client picks a random name each launch unless `--username` is set (`runClient2` uses `NexusDev2`). Each new name starts with no registrations.
- Mouse events swing the in-game camera, so in-world clicks can't be automated with computer use. Use GameTests, plus a person for real clicks. **Never rebind controls.**
- A harmless startup warning: `Error loading class: juuxel/adorn/...`.
- `makeMockServerPlayerInLevel()` is deprecated for removal. Replace it when moving Minecraft versions.
- Tournaments and seasons still use chat commands with clickable buttons. Friends, invites, ranked, team and rankings are in the N screen.
- The visitor's starter prompt is locked for the visit and restored when they leave. If their game crashes mid-visit, the host's copy of their player data keeps the lock; it only affects that host's world.

## Configuration
`config/battle_nexus.json` (created on first launch):
| Key | Default | Meaning |
|---|---|---|
| `backendUrl` | `"default"` | `"default"` (or no entry) = the public backend built into the jar at build time (`nexus_backend_url` in `gradle.properties`), so a fresh install is online with no setup. `""` = online features off. Any URL (e.g. `http://127.0.0.1:8787` for a local test backend) overrides it. |
| `devOffline` | `false` | Tolerate a failed Mojang `joinServer` (dev clients have no real session). Only works if the backend also runs with `--dev-offline`. |
| `uploadRegistrations` | `true` | Upload each stored registration to the backend for anchoring |
| `originMode` | `false` | Dedicated servers only: sign provenance entries this server creates (key in `config/battle_nexus_origin_key.json`) |

Backend flags: `--port` (default 8787, or `PORT`), `--relay-port` (default 8788, or `NEXUS_RELAY_PORT`), `--no-relay`, `--data <dir>` (or `NEXUS_DATA`), `--dev-offline`, `--admin-token <secret>` (or `NEXUS_ADMIN_TOKEN`).

## Decisions
| ID | Question | Status |
|---|---|---|
| D1 | What counts as legitimate | **Decided:** maxed or bred stats are fine. Police acquisition origin only. |
| D2 | Hosting | **Decided:** host mode, arena dimension on the host, small backend. No hub server. |
| D3 | Mega Showdown and client requirements | **Resolved:** Mega Showdown content is allowed only when the host and both players have the mod |
| D4 | Team source | **Default:** registered snapshots only |
| D5 | Backend platform | **Decided 2026-12-10: serverless.** Identity: Mojang player certificates (chat-signing keys) instead of join/hasJoined, so signed results can be checked offline by anyone. Lockstep battles over BitTorrent DHT discovery + Mojang identity + UDP hole punching + volunteer relays + GitHub Pages leaderboard (`docs/SERVERLESS_PLAN.md`). Earlier candidates, kept for reference: fully serverless (`docs/SERVERLESS_PLAN.md`: BitTorrent DHT + Mojang identity + UDP hole punching + volunteer relays + GitHub Pages leaderboard) or the Cloudflare free plan (`docs/LOCKSTEP_PLAN.md`)** (plan only, phase 0 determinism spike first). The Oracle kit below stays as the overflow backend (step 3 of that plan). Earlier the same day: **Oracle Cloud Always Free VM** (Ubuntu, Ampere A1 or E2.1.Micro). One-time kit in `deploy/oracle/`: `ORACLE_SETUP.md` (account, instance, security-list ingress TCP 80,443,8788), `install-from-windows.ps1` (scp + ssh), `setup.sh` (Java 21, systemd service `nexus-backend`, Caddy HTTPS on `<ip-with-dashes>.sslip.io`, iptables). The resulting URL goes into `nexus_backend_url` in `gradle.properties`, so players need no config. |
| D6 | Ask the Mega Showdown author before public release | **Open (user):** courtesy and licence check before shipping an integration |

## How to test
All commands run from the project folder in PowerShell with Java 21.

**Everything at once**
```powershell
.\gradlew.bat build
```
Expected: `BUILD SUCCESSFUL`, `fabric/build/libs/battle-nexus-0.0.1.jar`, `backend/build/distributions/backend-0.0.1.zip`.

**Core unit tests (122, plus 2 that need internet)**
```powershell
.\gradlew.bat :core:test
```
Glicko2Test 6, LegalityCheckerTest 8, NexusJsonTest 5, PokemonSnapshotTest 4, VerdictEngineTest 14, SeedProtocolTest 8, FormatClausesTest 4, OriginAttestationTest 2, BracketTest 5, RankTiersTest 4, LockstepPeerTest 13, BencodeTest 5, DhtClientTest 7 (a private 30-node DHT on localhost UDP: two players meet under a queue key, unrelated keys find nobody, forged announce tokens are refused, read-only players stay out of routing tables, game datagrams share the socket, a lookup with nobody answering ends on time, queue keys roll over), PeerConnectionTest 10 (see row 3d), AccountBindingTest 7, ReceiptTest 7, NexusRecordsTest 5 (see row 3e), CrawlerTest 4 (see row 3f), RelaysTest 3 (see row 3g). Last run 2026-12-10.

**Public DHT test (needs internet)**
```powershell
.\gradlew.bat :core:test -PrealDht=true --tests "com.battlenexus.core.dht.DhtClientTest.twoGamesFindEachOtherOnThePublicDht" -i
```
Also runs `AccountBindingTest.mojangsRealKeyListParses` if you swap the --tests filter. Two clients on this PC: one announces a random key on the real BitTorrent DHT, the other must find it within 10 s. Prints `[a] announced in … ms` and `[b] found a after … ms`. The DHT sees your public IP address, as with any torrent client. Last run 2026-12-10: 3/3 passed (found 1.4–3.0 s after a 3.8–4.6 s announce).

**Backend tests (40)**
```powershell
.\gradlew.bat :backend:test
```
BackendServiceTest 10, CompetitionAndIntegrityTest 7, RelayTest 5 (real sockets: token issuing, host behind NAT, guest proxy, denial, a dead parked host), RanksAndMatchmakingTest 15 (ranks, season badges, matchmaker, host choice, no-shows), ApiClientTest 2 (the real `NexusApiClient` over HTTP), HttpTransportTest 1. Last run 2026-12-07: 40/40.

**In-game GameTests (38, headless server with Cobblemon 1.8.4)**
```powershell
.\gradlew.bat :fabric:runGametest
```
Expected: `All 38 required tests passed :)`. Failure details are in `fabric/build/gametest/junit.xml`. No EULA is accepted: GameTest mode skips that check. Fabric runs GameTests on a **dedicated** server, so visitor tests mark players through `Visitors.TEST_VISITORS`. Last run 2026-12-10: 38/38 (unit tests 164/164, 2 internet-only tests skipped).
- Phase 1: `codecRoundTripPreservesPokemon`, `provenanceTravelsInsideThePayload`, `pokemonGainedWithNoSourceIsUnknown`, `pokemonGainedDuringACommandIsAdminCreated`, `cobblemonSpeciesDataDrivesLegality`, `registrationStoresAVerifiedCopyAndLeavesTheOriginalAlone`, `tamperedHistoryIsRejected`, `cannotRegisterSomeoneElsesPokemon`, `rightClickingTheRegistrarOpensTheMenu`
- Matches: `arenaIsItsOwnDimensionAndPlayersGoHome`, `hostChecksEveryTeamMember`, `fullMatchIsPlayedRecordedAndVerified` (also checks spectating), `rankedMatchUsesClausesAndShowdownAcceptsThem`, `leavingMidBattleForfeits`, `cannotStartWithAnIllegalTeamSize`, `onlineMatchNeedsBothPlayersToAgree`
- Phases 5–6: `originServerSignsItsOwnEntriesAndRegistrationCarriesThem`, `megaShowdownItemsNeedTheModEverywhere`
- Online flow: `visitorCannotChangeTheHostsWorld`, `visitorIsKeptInTheArenaLobby`, `onlineMatchWaitsForTheOpponentThenStarts`, `playerWhoDoesNotPickInTimeIsNamed`, `configUsesTheBuiltInBackendByDefault`
- Lockstep (phase 0): `sameSeedAndChoicesGiveTheSameBattleInTwoWorlds` (two separate battles, mirrored sides, opponent team rebuilt from JSON, same seed and choices: identical Showdown log; a control battle with another seed differs)
- Lockstep (phase 1): `lockstepBattleIsPlayedThroughMessagesOnly`, `aMoveChangedOnTheWayVoidsTheBattle`, `aTeamThatDiffersBetweenTheGamesIsCaughtAsADesync`
- Practice: `everyPracticeTeamBuilds`, `practiceBattleIsPlayedAndPlayerGoesHome`, `championAiPlaysTurnsWithItems`, `championDoublesStartsAndGivingUpSendsHome`

**Run the backend locally**
```powershell
.\gradlew.bat :backend:run --args="--port 8787 --data backend-data --dev-offline --admin-token change-me"
```
Leave out `--dev-offline` for real Mojang verification. Admin calls need the header `X-Admin-Token: change-me`.

### Client checks (need a person)
**P. Practice vs AI (one client, no backend). Start here: it's the quickest check.**
1. Start one client (`.\gradlew.bat :fabric:runClient`, or the jar in a normal Fabric install). Open a singleplayer world with a Pokémon or two in your party (`/pokegive garchomp level=50` if needed).
2. Press **N** → **Practice** tab. Expect: four difficulty buttons, the trainers for the selected one, their team icons (hover for item and moves), and your party below.
3. Pick **Rookie** → Random trainer → **Battle**. Expect: you're moved to the arena, a named trainer NPC stands on the far pad, and a normal Cobblemon battle starts against it. Play it out.
4. Expect at the end: "You beat …!" (or "… won."), and about 4 s later you're back where you were. The NPC is gone. Your party's HP and experience are exactly as before the battle.
5. Repeat with **Champion** and **Doubles**: the AI should switch and use items (Life Orb recoil, Leftovers healing in the battle log).
6. Mid-battle, open N → Practice → **Give up and go back**: you go home straight away.
7. Fallback without the screen: `/nexus practice "random:ACE" singles 50`, then `/nexus practice leave`.
**A. Two-client battle in one world (old manual path; check D now covers it with two clicks).** Keep it only for debugging the battle without the backend.
1. Run `.\gradlew.bat :fabric:runClient` and, in a second terminal, `.\gradlew.bat :fabric:runClient2`.
2. Client 1: create a Creative world with cheats, then Open to LAN. Client 2: join it from Multiplayer (it appears under LAN).
3. In each client: `/pokegive garchomp level=50` (or catch something), then use the Registrar (`/nexus registrar spawn`, right-click) → Registered Pokémon → Register from party.
4. Client 1: `/nexus challenge NexusDev2 singles 50`. Client 2: `/nexus accept <id>` (the id is in the challenge chat message). Both pick a team in the menu.
5. Expect: both players are sent to the arena dimension and a real Cobblemon battle starts. When it ends, both return home and each client shows the result **with the seed check passed**.
6. `/nexuslog` on either client shows the match. `/nexus history` shows it server-side.
7. Start another match. A third player (or the host, if they are not in it) runs `/nexus spectate <player>` and should see Cobblemon's spectator view.

**B. Relaunch the client:** sword icons in the main menu no longer show "8 Attack Damage".

**C. Capture stamp:** catch a wild Pokémon, then `/nexus provenance <slot>`. Expect **Legitimate** with `ACQUIRE CAPTURE · ball=…`.

**D. Online flow, two clicks (local backend). This is the next check to run.**
1. Start the backend: `.\gradlew.bat :backend:run --args="--port 8787 --relay-port 8788 --data backend-data --dev-offline --admin-token change-me"`. Stop any older backend first: a port-in-use error means one is still running.
2. Both clients' `run/config/battle_nexus.json` and `run2/config/battle_nexus.json` already have `"backendUrl": "http://127.0.0.1:8787"` and `"devOffline": true`.
3. Start `.\gradlew.bat :fabric:runClient` and `.\gradlew.bat :fabric:runClient2`. Each opens **its own** singleplayer world, with a registered Pokémon or two (Team tab in N, "Add" next to a party slot).
4. Expect, without typing anything: the status bar in N says "Online as …". (NexusDev and NexusDev2 are already friends from the earlier test.)
5. Client 1: press **N** → Play → **Invite** next to NexusDev2.
6. Client 2: a toast "Battle invite from …" appears. Press **N** → **Accept** (or click [Accept] in chat).
7. Expect, all by itself:
   - client 1's title gains "(hosting online)";
   - client 2 saves, leaves and appears in client 1's world, in the walled quartz lobby, in adventure mode;
   - both get the team picker; pick and press **Ready**;
   - both go to the arena and the battle runs;
   - afterwards, client 2 is taken back to its own world after about 6 s.
8. While client 2 is visiting, try to break a block, open a chest and use an item: each should be refused.
9. Ranked: both press **Find ranked** with the same format. Within a second or two they are paired, and the one in their own world hosts. The rest is the same as step 7, and the team picker shows a 1:30 countdown and both crafting-table (Unranked) icons.
10. Ranks: the Ranked card says "Unranked (5 to place)". After 5 ranked games the card, the Rankings tab and the ladder show a material icon and label (Wood for new players). To see a promotion quickly, play more games with the same winner.
11. No-show: pair up again, then on the guest press **Call off**. The guest's Ranked button should read "Missed a match: wait 2 min". The host is free to search straight away.
12. If anything stalls, send `run/logs/latest.log` and `run2/logs/latest.log` (lines with `[Battle Nexus]` and `relay`).
13. Tournament: client 1 runs `/nexusonline tournament create 2 singles-50 Test Cup`. Client 2 runs `/nexusonline tournament join <id>`. Client 1 starts it. The pairing arrives as a "Tournament" match, played the same way. `/nexusonline tournament show <id>` shows the champion.
14. Season: `curl.exe -X POST -H "X-Admin-Token: change-me" http://127.0.0.1:8787/v1/admin/season/roll`, then `/nexusonline season 1`.

**E. ORIGIN mode on a dedicated server:** set `"originMode": true`, start the server, then run `/nexus origin` (op) to see the key id. Trust it on the backend with `POST /v1/admin/origins/trust`. Catch a Pokémon on that server and register it; the registration should show `originVerified`.

**F. Mega Showdown:** install it on the host and both clients. A Mega Stone team should be accepted. Remove it from one client: the same team should be refused with a clear message.

## Publishing to GitHub and turning on the ladder

1. Install Git once: `winget install --id Git.Git -e`, then open a new PowerShell window in this folder.
2. Upload (first time and every update; it builds the mod first and puts the jar in `mod/battle-nexus.jar`, so the repository always has the latest build, and uploads nothing if the build fails): `.\push-to-github.ps1 -Repo https://github.com/rickdapretzelstick-cmd/Battle-Nexus`. The first push opens a GitHub sign-in window.
3. On GitHub: **Actions** tab → enable workflows if asked → **Leaderboard** → **Run workflow**. It creates the `gh-pages` branch (an empty ladder until someone plays).
4. **Settings → Pages**: Source "Deploy from a branch", branch `gh-pages`, folder `/ (root)`. The ladder appears at `https://rickdapretzelstick-cmd.github.io/Battle-Nexus/` (Pages needs a public repository on a free plan).
5. Put that address in `gradle.properties` as `nexus_leaderboard_url`, rebuild (`.\gradlew.bat build`), and the Find Match tab shows the ladder and its "Full ladder on the web" link.