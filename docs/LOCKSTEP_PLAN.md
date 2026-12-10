# Lockstep battles: free to run, no ceiling on players

Status: **plan** (2026-12-09). Nothing below is built yet. It replaces "guest visits host world" for online play. Same-world battles and practice stay as they are.

## The goal
- Players stay in their own world. Nobody visits anybody.
- Running it costs **$0**. If usage ever outgrows a free tier, the worst case is "busy, try later", never a bill.
- No ceiling: player growth is absorbed by pushing work onto the players' own PCs, not onto a server.

## How a battle works
1. **Match found.** Both clients get a match id from the matchmaker.
2. **Handshake** (one message each):
   - the ruleset fingerprint (see Determinism);
   - the team (the opponent's client needs it to simulate);
   - a hash commitment to a random number.
3. **Seed.** Both reveal their random numbers. The battle seed is the hash of both, so neither player picks it. This is the commit-reveal seed we already have.
4. **Both clients start the same battle locally:**
   - the local player is a normal `PlayerBattleActor`;
   - the opponent is a new `RemoteBattleActor` backed by a trainer NPC in the arena. Practice already proved NPC-backed actors work.
5. **Each turn:**
   - each client sends its choice, plus a hash of the battle state after the previous turn;
   - the server **holds both choices and releases them together**, so nobody sees the other's move first;
   - each client feeds the opponent's choice into its own battle.
6. **Desync check.** If the state hashes ever differ, the match is void: no rating change, and the logs are kept for a dispute.
7. **End.** Both clients report the winner. If they agree, the rating is recorded. If they disagree, it goes to the existing dispute flow.

Per battle the server sees about 2 messages per turn plus a handful at the start and end: roughly **60 tiny messages**.

## Determinism (the part that has to be proven first)
Both games must produce the identical battle from the same seed, teams and choices. A **ruleset fingerprint** is a hash of:
- the Cobblemon and Showdown versions;
- the Battle Nexus version;
- the species, move, ability and item data actually used by both teams, so datapacks that change a move are caught;
- the Mega Showdown version, if present.

Different fingerprints are never paired. The matchmaker queues by fingerprint, so one mod pack's players only meet each other.

**Phase 0 is a go/no-go spike:** a GameTest that runs the same seeded battle twice in one server, with the same scripted choices, and compares turn-by-turn logs and final state. If Cobblemon won't let us seed Showdown, or something isn't reproducible, we find out before building anything else.

## Where the server runs: Cloudflare free plan
Cloudflare Workers plus Durable Objects (SQLite storage).

**Free-plan limits (Durable Objects):**
- 100,000 requests a day, where WebSocket messages count as requests;
- 13,000 GB-s of run time a day.

**When a limit is hit:** further calls fail with an error until 00:00 UTC. Nothing is billed.

| Durable Object | Job |
|---|---|
| `Lobby` (sharded by player id) | One WebSocket per online player: presence, friends, invites, "match found". Uses the Hibernation API, so idle players cost no run time. Keep-alive pings use `setWebSocketAutoResponse`, which doesn't wake the object or cost anything. |
| `Queue` (one per format and fingerprint) | Ranked matchmaking. |
| `Match` (one per battle) | Handshake, holding and releasing choices, state-hash comparison, turn timer, result. Deleted after the battle. |
| `Ladder` | Ratings, seasons, match history (SQLite). |

**Budget, counting every message as a full request** (worst case):
- about 60 messages per battle, plus about 10 for matchmaking and auth;
- that's roughly **1,400 ranked battles a day** before any change.

If Cloudflare applies its 20:1 WebSocket ratio to the free cap the way it does for billing, that becomes about 25,000 a day.

## The "message diet" rules
These keep the budget per battle, not per online player:
1. **No polling, ever.** Today's client polls for presence, signals and the queue; that has to go. Everything is pushed over the one hibernating WebSocket.
2. **Batch.** A choice and the state hash travel in one message. The handshake is one message.
3. **Registrations stay on the player's PC.** The team goes to the opponent once, in the handshake. A friend's roster is fetched only when asked.
4. **Connect only while it matters.** The WebSocket opens when the N screen is open, while queued or in a match, or while friends' presence is switched on.

## No ceiling: what happens if it outgrows the free tier
The client gets an ordered list of backends baked in, so each step can be added without players doing anything.

1. **Step 1: Cloudflare free** (above). It handles thousands of battles a day.
2. **Step 2: peer-to-peer turns.**
   - The `Match` object only does the introduction (signalling). The choices then flow directly between the two players.
   - Commit-reveal per turn replaces the server's hold-and-release: each player sends the hash of their choice, then the choice itself.
   - Server cost per battle drops to about 6 messages, so roughly 15,000 battles a day for free.
   - Uses Google's free public STUN servers for UDP hole punching. About 1 in 5 players can't connect directly, and those fall back to step 1.
3. **Step 3: overflow backend.**
   - The Oracle Always Free VM kit already written (`deploy/oracle/`) runs the same protocol in Java.
   - The client tries Cloudflare first and moves to Oracle when Cloudflare answers "over quota".
   - Oracle's free VM has no request cap.

Each step is only built if the one before it actually runs out.

## Cheating
- **Results:** both clients must agree on the winner and on every turn's state hash. One hacked client can only void a match, not win it. Repeat voiders get flagged, using the existing dispute and flag system.
- **Seeing moves early:** prevented by hold-and-release (step 1) or by commit-reveal (step 2).
- **Seeing the opponent's team:** a hacked client can read the opponent's items and moves, because it has to simulate them. Host mode has the same weakness, and team preview already shows species.
- **Pokémon legitimacy:** provenance checks run on the receiving client during the handshake, as they do today.
- **Stalling:** the `Match` turn timer forfeits a player who doesn't choose in time.

## Disconnects
- The `Match` object keeps the list of choices made.
- A player who reconnects within 60 s replays the choices from the same seed to rebuild the battle, then carries on.
- After 60 s, they forfeit.

## What changes in the code
| Area | Change |
|---|---|
| `fabric` | `RemoteBattleActor`; `LockstepMatchService` (replaces visiting for online matches); a fingerprint builder; a state hash; the arena NPC from practice reused for the opponent. |
| `core` | Lockstep protocol messages (JSON); a WebSocket client in place of polling (`java.net.http` has one built in). |
| `worker/` (new, TypeScript) | The four Durable Objects. Rating maths ported from Java and checked against **shared test vectors** (one JSON file run by both the Java and the TypeScript tests), so the two can't drift apart. |
| `backend` (Java) | Kept as the step 3 overflow backend and for local testing, speaking the same protocol. |
| Removed from online play | World visiting, the visitor lockdown, the lobby and the TCP relay. They stay in the codebase until lockstep is confirmed in game. |

## Order of work
| Phase | Work | Done when |
|---|---|---|
| 0 | Determinism spike (GameTest) | **Done 2026-12-09: GO.** `LockstepGameTests.sameSeedAndChoicesGiveTheSameBattleInTwoWorlds` passes, and `RemoteBattleActor` exists (it waits for its choice; an instantly answering side 1 hangs Cobblemon). |
| 1 | `RemoteBattleActor` plus an in-process lockstep pair | **Done 2026-12-09.** `LockstepPeer` (core) plus `LockstepService`/`LockstepBattle` (fabric). Two sessions joined only by delayed messages play to the same winner, final state and log; a changed move and a mismatched team are both caught. |
| 2 | Protocol plus the Java backend speaking it | A GameTest plays a full lockstep battle through the Java backend. |
| 3 | Cloudflare worker plus shared test vectors | Worker tests pass (Miniflare, run locally). Same protocol tests as phase 2. |
| 4 | Client WebSocket, no polling; message counter in logs | One battle uses about 60 messages or fewer. |
| 5 | You deploy the worker (free account, one command) and send me the URL | Two real clients battle from their own worlds. |
| 6 (only if needed) | Peer-to-peer turns, then Oracle overflow | — |
