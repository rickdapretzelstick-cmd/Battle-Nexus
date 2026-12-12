# Competitive parity: what competitive Pokémon has that Battle Nexus must have

Written 2026-12-12. Reference points: Pokémon Showdown's "Standard" ruleset and Smogon-wide clauses, and official VGC
(Play! Pokémon / Pokémon Champions) rules: team preview, bring 6 pick 4 in doubles, 90-second preview, turn timer and
"your time" clock.

## The build prompt

> Online battles (lockstep: each player in their own world) must play like a competitive battle:
>
> 1. **Team preview.** After the stadium walk-out, before the first turn, show both teams. Yours in full (item, moves);
>    theirs as species, form, level, gender and shininess only (Showdown's closed team sheet). Singles: pick your lead,
>    the rest follow in team order. Doubles: bring four of six and pick their order; the first two lead (VGC).
>    90 seconds; when time runs out the team goes in its built order. The pick must stay secret until both have picked:
>    send it as the first commit-reveal "choice" of the lockstep protocol (committed now, revealed only once the other
>    side has committed), so neither game can see the other's pick first, and both games build the battle from the same
>    two orders.
> 2. **Standard rules in every online battle.** In battle: Sleep Clause Mod and Endless Battle Clause (Showdown rules,
>    passed in the format's rule set, the same in both games). For ranked teams: Species Clause, Item Clause (doubles,
>    as in VGC), OHKO Clause, Evasion Moves Clause, Evasion Items Clause, Moody Clause, and no Mythical or restricted
>    legendary Pokémon. Check your own team before queueing and the opponent's team when it arrives (call the battle off
>    if it breaks them). Online battles skipped all of this; only the old hosted mode had Species/Item/Sleep.
> 3. **Timers.** 60 seconds per decision (then the game picks for you: Showdown's "default"), 7 minutes of total thinking
>    time per player (then you forfeit). Both go through the normal choice path, so the other game sees exactly the same
>    move. Countdown on the action bar near the end. If the other game stays silent for 150 s while it's their move and
>    yours is in, call the battle off (it was hanging forever).
>
> Fix: also drop a late click after the timer has already chosen (no double move).

## Done in this build

All three above. Tests: `FormatClausesTest` (every ranked clause, Item Clause doubles-only), GameTest
`teamPreviewLeadIsHiddenUntilBothPickAndBothGamesUseIt` (A leads with its last Pokémon; B's game gets the pick only after
committing its own and its opponent sends out that lead; the whole battle still matches in both worlds).

## Gaps left for later builds

| Gap | What competitive play has | Size |
| --- | --- | --- |
| Best-of-3 sets | VGC plays Bo3, both see the same teams all set, team preview each game | medium |
| Battle info overlay | Showdown shows stat stages, weather/terrain, hazards, screens, possible abilities, speed range | medium |
| Open team sheets option | VGC open team lists: items, moves, abilities and Tera types shown at preview | small |
| Checking the opponent's team legality | today the receiving game trusts the other game's copies (rules are checked, provenance isn't) | large |
| Replays | Showdown replays you can rewatch and share | large |
| Spectating online battles | Showdown spectators; only the hosted mode has spectating | medium |
| Team preview in practice | the AI trainers' teams are visible, but you can't pick a lead | small |
| Game clock | VGC's 20-minute game limit with a tiebreak | small |
