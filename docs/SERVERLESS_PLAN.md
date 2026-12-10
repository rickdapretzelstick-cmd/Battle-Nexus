# Serverless Battle Nexus: no server at all

Status: **plan** (2026-12-09). It builds on `LOCKSTEP_PLAN.md`: battles are still lockstep, each player simulating the same seeded battle. What changes is the connection between players. **Nobody runs a server.** The players themselves, plus infrastructure that already exists for free, carry everything. Capacity grows with the number of players instead of being capped by a free tier.

## The pieces, all of them free and already running worldwide
| Job | Uses | Why it has no ceiling |
|---|---|---|
| Finding players (matchmaking, presence, invites) | **BitTorrent's Mainline DHT**: millions of always-on nodes run by torrent clients. Java library: `mldht`. | We add only a few tiny lookups per player. The network is the size of the torrent world. |
| Proving who someone is | **Mojang's session server**, the same check every Minecraft server does on join. | Each player already has a paid account. One check per match. |
| Connecting two players | **UDP hole punching** straight between the two PCs. The DHT already tells each side the other's public address and port. | Direct. Nothing in the middle. |
| Players whose router blocks that (about 1 in 5) | **Volunteer relays**: other players' games with open routers forward the tiny lockstep messages. | Relays grow with the player count. A battle is a few KB, so relaying costs a volunteer nothing noticeable. |
| Global leaderboard | **GitHub Actions** (free for public repos) crawls the DHT hourly, checks the signed results, and publishes `leaderboard.json` to **GitHub Pages / Cloudflare Pages**. | Static files on a CDN. Reads are free and unmetered. |

## How each part works

### Finding a match
- Each queue has a well-known key: `sha1("battle-nexus/ranked/" + format + "/" + fingerprint + "/" + 10-minute window)`.
- A player looking for a game announces themselves on that key with `announce_peer` (BEP 5) and reads who else is there with `get_peers`.
- Pairing is decided the same way by both sides, with no coordinator: sort the waiting players by rating; neighbours whose ratings are close pair up, and the lower player id makes the first move. A lost race just means trying the next neighbour.
- Friends and invites: each player has a **mailbox**, a BEP 44 signed, mutable DHT item under their key. It holds online status plus the latest invite. Friends check it every 30–60 s while the N screen is open.

### Identity and keys
**Changed 2026-12-10 (built in phase 4):** identity uses the **Mojang player certificate** instead of the join/hasJoined handshake first planned.
- Every Minecraft account gets an RSA "profile key" from Mojang (the key the game signs chat with). Mojang signs `uuid + expiry + public key`. Anyone with Mojang's public keys (`api.minecraftservices.com/publickeys`) can check that signature **offline, at any later time**.
- **At match start** each player signs the encrypted connection's session transcript with that key and sends their certificate. Someone in the middle has different session keys on each side, so the signature fails. Nothing is played until both accounts are proven.
- **Match receipts are signed with the same keys.** That is the big gain over join/hasJoined, which only proves identity to the one opponent at that moment: a receipt stays checkable by anyone (the crawler, other players) forever, so forging a result needs both accounts' private keys.
- Each install also has an Ed25519 key, which its DHT record is signed with (BEP 44 requires Ed25519). Receipts carry both players' install keys, so from any receipt you can find both records.
- Accounts without a Mojang key (offline mode, no Microsoft login) can't play rated online matches.
- Alt-account farming costs a Minecraft account per alt.
### Connecting
- Both sides already have open UDP mappings from talking to the DHT.
- Each fires packets at the other's address and port at the same moment, which opens most home routers.
- On top of UDP: a small reliable channel with sequence numbers, acks and retries. Lockstep needs only a few messages a turn, so this stays simple.
- **Fallback:** if there's no direct connection within 5 s, both connect to a relay:
  - Players with open routers advertise themselves on the key `sha1("battle-nexus/relays")`.
  - A relay only forwards encrypted packets (the session key is agreed in the handshake), so it can't read or alter the battle.
  - It can only drop packets, which simply looks like a disconnect.
  - Players can switch off acting as a relay in the config.

### Battle (lockstep, peer to peer)
- **Seed:** commit-reveal of both players' random numbers.
- **Each turn:** commit-reveal of the choices. Each side sends the hash of its choice; when both hashes are in, both reveal. Nobody sees the other's move first.
- **Desync check:** both send a state hash every turn. A mismatch voids the match.
- **Turn timer:** both clients enforce it. Whoever doesn't commit in time forfeits, and both sign that.

### Ratings without a server
- **The receipt:** at the end, both clients sign one **match receipt**: both ids, the result, the turn count and the final state hash.
- **Disagreement:** if the two clients disagree, there's no receipt, so the match doesn't count. The disagreement goes into each player's local record.
- **Publishing:** each player publishes a **record**, a signed BEP 44 item holding their current rating plus links to recent receipts. Receipts are stored as immutable DHT items, addressed by their hash.
- **Hiding a loss doesn't work:** the winner's record holds the same receipt, signed by the loser. When the crawler or an opponent checks a player, it cross-checks the opponents' records, so a missing loss shows up.
- **Expiry:** DHT items expire after a couple of hours, so each game republishes its own record and receipts while running. The crawler keeps a permanent archive in the leaderboard repo, which is also how an offline player's history survives.
- **Rating maths:** the same Glicko code as today, run deterministically from receipts. Anyone (client, crawler, opponent) gets the same number.

## Honest trade-offs
- **Matchmaking is slower:** a DHT lookup takes 1–5 s, against under a second with a server. Fine for a battle queue.
- **The leaderboard is hourly, not live.** Your own rating is live on your own screen.
- **Collusion:** two real accounts trading wins is possible, as on any ladder. The crawler flags pairs that mostly play each other.
- **Firewall prompt:** Windows Firewall asks once to allow Java on UDP, as it does for LAN worlds.
- **Disputes:** there's no admin to settle them. A disputed match just doesn't count.
- **First-time bootstrap:** the DHT needs one known node to start from. The standard public bootstrap nodes (`router.bittorrent.com` and others) are used by every torrent client.
- **Some school and work networks block torrent traffic.** For those, an optional tiny fallback (the Cloudflare free plan from `LOCKSTEP_PLAN.md`) can be baked in as a second route.

## What changes in the code
| Area | Change |
|---|---|
| `core` | DHT node (mldht, MPL-2.0: fine to ship unmodified as a dependency inside our jar, check its LICENSE first); queue/mailbox/record formats; UDP reliable channel; relay client and server; commit-reveal turns; receipts. |
| `fabric` | Same lockstep pieces as `LOCKSTEP_PLAN.md` (`RemoteBattleActor`, fingerprint, state hash, NPC opponent); Mojang key binding through the game's own session service. |
| `core/crawler/` | The crawler (kept in core: it reuses the DHT, receipt and rating code) plus `.github/workflows/leaderboard.yml`, which publishes `leaderboard/*.json` and a page. |
| `backend` | No longer needed for players. Kept for local tests and as the optional fallback route. |

## Order of work
| Phase | Work | Done when |
|---|---|---|
| 0 | Determinism spike (same as the lockstep plan) | **Done 2026-12-09: GO** (see `LOCKSTEP_PLAN.md`). |
| 1 | Lockstep pair in one process (`RemoteBattleActor`) | **Done 2026-12-09** (see `LOCKSTEP_PLAN.md`). |
| 2 | DHT spike: two mod instances find each other on a queue key on the real DHT | **Done 2026-12-10.** `core/dht/DhtClient` (own minimal KRPC client, read-only node, no library). On the public DHT, 3 of 3 runs: announce 3.8–4.6 s (stored on 6–8 nodes), the second instance found the first 1.4–3.0 s later. Not yet wired into the mod. |
| 3 | UDP hole punch, reliable channel, relay fallback | **Done 2026-12-10 (headless).** `core/net/`: `PeerConnection` (hole punch, X25519 + AES-256-GCM, reliable ordered fragments, pings, failover to relay), `PeerMux` (one socket, many connections, optional relay), `RelayNode` (volunteer relay; sees ciphertext only; 2 ends per pair, byte cap). GameTests: a full lockstep battle over real UDP sockets (direct), and the same with the direct path firewalled (relay). Unit tests through emulated cone and symmetric NATs, 36% loss, tampering. Not yet: real NATs between two PCs, relay discovery on the DHT, wiring into the mod's queue. |
| 4 | Mojang key binding, receipts, records, rating replay | **Done 2026-12-10 (headless).** `core/identity/` (`PlayerCertificate`, `MojangTrust`, `AccountBinding`), `core/receipt/` (`MatchReceipt`, `ReceiptExchange`, `RatingReplay`), BEP 44 get/put in `DhtClient`, `core/dht/NexusRecords` (chunked blobs, signed records), `fabric/p2p/NetMatch` (connect → accounts → battle → receipt). Two-client GameTest: queue on a DHT → UDP → accounts → battle → both sign → records published → a third client rebuilds identical ratings from the DHT. Not yet: real Mojang certificates in a real client, a queue button, republishing. |
| 5 | Crawler and Pages leaderboard | **Done 2026-12-10 (headless).** `core/crawler/Crawler` (in core, run with `./gradlew :core:crawl`) plus `core/dht/PlayerIndex`; `.github/workflows/leaderboard.yml` publishes to gh-pages hourly. Tested on a private DHT (finds players through receipts, rejects forgeries, counts hidden losses, archive survives DHT expiry) and run once against the public DHT. Also built: the Find Match queue (`fabric/p2p/Matchmaker`) and tab, and relay discovery (`core/dht/Relays`: reachable games list themselves on the DHT; both players pick the same relay). Not yet run on GitHub. |
| 6 | Real test: two PCs on different networks | You and a friend play a ranked match with nothing hosted. |
