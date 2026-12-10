# Provenance Firewall: "was this Pokémon actually obtained in game?"

Written 2026-12-06, after a project-owner decision.

**Policy decision (owner):** perfect IVs/EVs, maxed stats, hidden abilities and breeding-mod output are **fair game**. The firewall does **not** police how strong a Pokémon is. It polices **where it came from**: it must have been caught, hatched, received as a starter, traded from another legitimate Pokémon, or produced by an allow-listed breeding mod. Pokémon conjured by commands, NBT editing or spawn-and-catch exploits are blocked from ranked play.

Tags: **[V]** verified, **[U]** unverified. All event and field names below were checked with javap against the Cobblemon 1.8.4 jar on 2026-12-06.

---

## Layer 1: Legality gate (re-run at registration, by the host, and by the guest; applies to every source)

This stops data that could not exist in an unmodded game, whatever its origin claims.

| Check | Rule | Maxed OK? |
|---|---|---|
| Species and form | exists in the checker's Cobblemon species registry | — |
| Moves | each move is in the form's level-up, TM, tutor **or egg-move** list (egg moves allowed for breeding) | ✅ |
| Ability | a normal or hidden ability of that form | ✅ |
| IVs / EVs | IV 0–31, EV ≤ 252 each and ≤ 510 total | ✅ 31s and 252s allowed |
| Level | 1–100, and met-level ≤ current level | ✅ |
| Held item, ball, tera type | exist in registries | — |
| Evolution chain | current species is reachable from the recorded origin species | — |

## Layer 2: Provenance stamp (origin side, recorded when the Pokémon is acquired)

The Battle Nexus mod (ORIGIN role on a server, or the client exporter in singleplayer) listens at the **moment a Pokémon enters a player's possession** and writes a stamp:

```
Provenance { method, originId, ownerUuid, timestamp, ball, dimension+pos?,
             originSpecies, metLevel, sourceEventId, prevStampHash?, mac }
```

Stored in two places: in the Pokémon's own persistent data (`Pokemon.getPersistentData()`, a `CompoundTag` **[V]**), so it travels with the Pokémon, and in the origin's **append-only, hash-chained ledger**. The chain model and verdict engine are implemented and unit-tested in `core/provenance`.

| Acquisition | Hook | Method |
|---|---|---|
| Wild capture | `CobblemonEvents.POKEMON_CAPTURED` (`PokemonCapturedEvent`: pokemon, player, ball entity) **[V]** | `CAPTURE` |
| Starter | `STARTER_CHOSEN` **[V]** | `STARTER` |
| Egg hatch (Cobblemon's own breeding, or a breeding mod) | `HATCH_EGG_POST` **[V]** (Cobblemon 1.8 also has `COLLECT_EGG`) / breeding-mod adapter / storage-add fallback | `HATCH` |
| Fossil revival | `FOSSIL_REVIVED` **[V]** | `FOSSIL` |
| Trade between players | `TRADE_EVENT_POST` **[V]**: the new entry links to the old chain | `TRADE` |
| Evolution | `EVOLUTION_COMPLETE` **[V]**: keeps the chain and appends an entry | (unchanged) |
| `/pokegive`, `/pokeedit`, `/givepokemon`, etc. | command-execution hook | `ADMIN_CREATED` (**tainted**) |
| Capturing a Pokémon spawned by `/pokespawn` | entities spawned by commands get a tag, so capturing one taints it | `ADMIN_CREATED` |
| Anything else that shows up in the party/PC | catch-all `POKEMON_GAINED` **[V]** with no preceding known event | `UNKNOWN` |

**Breeding mods.** A config allow-list (`trustedSources: ["cobbreeding", ...]`) plus small adapters. When an allow-listed mod creates a Pokémon (identified by its own event, or by the call stack and egg markers in the catch-all), it gets the stamp `HATCH (via <mod>)`. Server admins choose which mods to trust.

**Legacy Pokémon** caught before the mod was installed have no stamp. They get `LEGACY` if they carry Cobblemon's own original-trainer and caught-ball data (`getOriginalTrainer()`, `getCaughtBall()` **[V]**) and the OT matches the owner. Per-format config decides whether `LEGACY` is accepted in ranked (suggested: yes during the launch season, then off).

## Layer 3: Anchoring (stops after-the-fact fabrication)

Origin servers and online singleplayer clients stream each new ledger entry (hash only, plus the Pokémon UUID) to the Nexus Backend **as it happens**. When a Pokémon is registered later, the backend requires its stamp hash to be **already anchored before the registration**, and checks that the chain is unbroken. Making up a catch after the fact therefore means forging an anchor in the past, which cannot be done after the fact.

Singleplayer anchors opportunistically whenever the game has internet. Entries made offline are anchored late and marked as such.

## Layer 4: Anomaly flags (soft: flag for review, never auto-ban)

- Catch or hatch rate well above normal play (for example 40 legendaries in an hour)
- Shiny rate far above the configured odds
- A Pokémon UUID registered by two owners without a matching `TRADE` chain
- Ledger gaps or reordered timestamps
- One origin server producing outlier stats across many players

## Verdict → what it unlocks

| Verdict | Ranked (verified) | Open ladder | Casual / friends |
|---|---|---|---|
| `CAPTURE`, `STARTER`, `HATCH`, `TRADE` with an anchored, unbroken chain | ✅ | ✅ | ✅ |
| `LEGACY` | config (on at launch) | ✅ | ✅ |
| `UNKNOWN` | ❌ | config | ✅ |
| `ADMIN_CREATED` | ❌ | ❌ | ✅ in private matches only |
| Fails Layer 1 | ❌ | ❌ | ❌ |

## Honest limits

| Source | What the firewall guarantees |
|---|---|
| **Server with the ORIGIN mod** | Strong. Players cannot touch the server's data. Commands, spawns and edits are caught at the source, and anchoring stops later invention. The remaining trust is in the **server operator**, who could patch the mod. Mitigation: server approval, revocable keys, Layer 4 per-server statistics. |
| **Singleplayer** | **Catches honest-mode cheating**: `/pokegive`, `/pokespawn`-and-catch, creative-menu Pokémon, and Pokémon added while the mod was removed (no stamp → `UNKNOWN`). It **cannot** stop someone who edits NBT *and* forges a stamp with the local key, which is extractable because it ships on their machine. Anchoring and anomaly flags make this harder and more detectable, but not impossible. Treat singleplayer `CAPTURE` as "very likely legitimate", not proven. |
| **Server without the mod** | No provenance is possible. Its Pokémon can only come in through the published Integration API, if that server implements it. |

## Implementation placement
- `core/provenance`: stamp model, chain hashing, verdict engine, legality rules (pure Java, unit-tested)
- `fabric/origin/provenance`: event hooks, command taint, spawn tagging, ledger, anchor client
- Registration pipeline (client/ORIGIN → backend): runs Layers 1 → 3 and records the verdict on the registration. Host and guest re-check Layer 1 and the recorded verdict at match start.
- Scheduled for **Phase 1** (local stamps and legality, as the ledger is needed from day one so early catches count) and **Phase 5** (anchoring, cross-server chains)
