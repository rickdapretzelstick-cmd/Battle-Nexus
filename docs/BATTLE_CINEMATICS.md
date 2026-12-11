# Battle cinematics: director camera and the VS intro

2026-12-11. Two client-side features for Nexus battles (online and practice), both in the arena dimension.

---

## 1. The director camera

### What it should feel like

A TV-broadcast director, not a drone. Calm, readable framing while you choose a move; a quick, punchy
sequence when something happens (an attack, a hit, a faint, a send-out); then back to calm. It never fights
the battle UI, never shakes you sick, and never hides what you need to see.

### Subjects

Found each tick on the client, never sent over the network:

- **You:** the local player.
- **Them:** the opponent's stand-in (the player-skinned NPC, or the practice trainer): the living entity
  nearest the far trainer pad.
- **Your Pokémon / their Pokémon:** battling Pokémon entities in this stadium, sorted by which pad they're
  nearer to. Doubles has two per side.
- **The field:** the stadium centre (each stadium sits at x = n·512, z = 0, floor y = 64), axis along x.

### Events (what the director reacts to)

Read from Cobblemon's client battle state each tick: no packet hooks, so nothing breaks if Cobblemon changes
its internals.

| Event | How it is noticed |
|---|---|
| **Choose** | `ClientBattle.mustChoose` becomes true (you are picking a move) |
| **Attack** (side) | A new battle-log line whose first active-Pokémon name is that side's ("Pikachu used…") |
| **Hit** (side, amount) | An active Pokémon's HP goes down; amount = fraction of max HP lost |
| **Faint** (side) | HP reaches 0 |
| **Send-out** (side) | A slot's Pokémon changes (a different Pokémon UUID in that active slot) |

Events closer together than 0.25 s are merged (an attack line and its hit often arrive in the same tick).

### Shots

Each shot is a function of time: camera position plus a look-at point, built from subject positions.
Distances scale with the subject's height (a Wailord is framed wider than a Joltik).

| Shot | Use | Camera |
|---|---|---|
| **Establish** | first seconds, calm filler | Slow orbit (6°/s) around the field centre at 14 blocks, 6 up, looking slightly down |
| **Shoulder** | choosing a move (default calm shot) | Behind and right of your Pokémon, low; looking at their Pokémon; slow 4 s push-in |
| **Two-shot** | calm filler | Side-on, perpendicular to the axis on your side, both Pokémon framed, gentle crane up |
| **Hero** | your/their attack | Low front three-quarter of the attacker, 10° arc around it while it acts |
| **Reverse** | their attack | Behind their Pokémon looking at yours (the reverse of Shoulder) |
| **Impact** | hit | Close on the target, a quick push-in, shake scaled by damage |
| **Faint** | faint | Slow push-in on the fainted Pokémon, slightly high, 2.5 s |
| **Send-out** | send-out | From beside the trainer, dolly toward the new Pokémon |

### Rules that make it look good

1. **Calm vs action.** When choosing, cycle calm shots (Shoulder → Two-shot → Establish) every 6–9 s with
   long eased blends (1.5 s). Action shots interrupt immediately.
2. **Cut or blend.** Going between related shots (same subject, close camera spots) blends; jumping to a
   different subject or far spot cuts. A cut is never closer than 0.8 s to the last cut (no strobing).
3. **Blends move along an arc** around the look target, not straight through it (no camera flying through
   a Pokémon), with smootherstep easing in and out.
4. **The 180° line.** The field axis is the line of action. Calm shots and your attacks stay on your side
   of it; their attacks may use the Reverse shot, entered only by a hard cut (the standard reverse-shot rule),
   so left/right never flips mid-move.
5. **Minimum holds.** Action shots hold at least 1.2 s; calm shots at least 4 s. An attack holds until its
   hit lands (or 2.5 s), then Impact.
6. **No jitter.** Subject positions go through a critically damped spring (half-life 0.12 s) before shots
   use them, so idle animations and bobbing don't shake the camera; the look-at has its own spring.
7. **Shake is earned.** Only Impact shakes: amplitude ∝ damage (cap 1.2°), 0.35 s decay, smooth noise
   (not random per frame). Faint: none.
8. **Stay in the stadium.** Camera clamped above the floor (≥ 0.4 blocks) and inside the stadium bounds;
   if a subject is missing (not sent out yet) the shot falls back to Establish.
9. **Readability first.** During Choose the camera is on your side, your Pokémon in the lower-left third,
   theirs upper-right, so the battle UI (bottom/left) never covers the action.
10. **Opt-out.** Config `battleCamera` (on by default) and a "Battle camera" key in Controls (unbound by
    default; bind it to toggle mid-battle). Off = the normal first-person view.

### How it hooks in

- A mixin at the end of `Camera.setup` replaces position and rotation and marks the camera detached (so
  your own player model is drawn).
- The first-person hand and the crosshair are hidden while it runs.
- Nothing is sent to the server; both players' games direct their own shots.

---

## 2. The VS intro ("clash" splash)

### The idea

When the battle starts, the screen splits along a diagonal slash: you on the left, your opponent on the
right, each with their **partner Pokémon towering behind them**, and a big **VS** slammed into the slash.
About 3.5 seconds, then it wipes away into the battle (the director camera's Establish shot is already
running underneath).

### Timeline (seconds)

| t | What happens |
|---|---|
| 0.00 | White flash frame, screen dims to 65 % black |
| 0.05–0.50 | The two halves slide in from their sides along the slash (ease-out-back: a small overshoot that lands) |
| 0.15–0.60 | Partner Pokémon rise into place behind each trainer (scale 0.85 → 1, slight upward drift) |
| 0.55 | The slash ignites: a jagged white-gold bolt with a glow, sparks thrown along it |
| 0.65 | **VS** slams in: scale 3 → 1 with ease-out-expo, tilt −8°, gold with a thick dark outline; a 0.3 s screen shake and radial burst lines |
| 0.65–2.90 | Hold: speed lines stream behind each half, the halves drift apart a hair, VS breathes (±3 %), names and partner names fade in under each trainer |
| 2.90–3.50 | Exit: the slash flares to full white and widens into a wipe, everything fades into the battle |

### Look

- **Halves:** your side teal (`#1F8C96` → `#0E3F47` gradient), theirs crimson (`#B8323A` → `#4A1218`), each
  with animated diagonal speed lines in a lighter tint. The slash runs from 58 % width at the top to 42 % at
  the bottom.
- **Trainers:** real 3D models (your own player; the opponent's stand-in wearing their skin), lower third,
  facing toward the middle, lit.
- **Partner:** the Pokémon's real 3D model, about 1.6× trainer height, behind and above, turned toward the
  middle. Shiny and form aspects are kept.
- **Names:** at 2× (pixel-exact), with "& Partner name" under it in the side's light tint.
- **Clipping:** each half's models are cut at the slash, so nothing pokes into the other side; the slash is
  drawn last and covers the seam.
- Respects GUI scale; never longer than 3.5 s.

### The partner

- **Choose it in the Team tab:** pick a registered Pokémon, press **Set partner** (a star marks it). Without a
  choice, the partner is the first Pokémon of your battle team.
- Only your own registered Pokémon can be partners (no showing off Pokémon you don't have).
- **Online:** your partner's species and looks travel in the battle hello; the other game shows it behind
  you. **Practice:** the trainer's ace is their partner.
- Cosmetic only: it never affects the battle.
