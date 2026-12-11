# Battle Nexus UI: critique and redesign ("Crisp Nexus")

2026-12-10. Layout and features stay as in the mockup (tabs, two cards per tab, same places for everything).
What changes is how it is drawn.

## What is wrong with the current UI

1. **Fuzzy everywhere.** Every frame, card, button, slot and icon is a piece cut out of the mockup picture,
   which is a compressed web image. The cuts carry its blotches and soft edges, and the game stretches them
   to odd sizes with smoothing on (`"blur": true`), so no edge lands on a whole pixel.
2. **Text baked into pictures.** The title, the six tab names and the Find Match headings ("Your results",
   "Your team:", "Ladder", the four step names, the footer line) are part of the images: blurry, and they
   can't change or be translated.
3. **Smeared lettering.** Labels are scaled by arbitrary amounts (1.59×, 1.71×…), so Minecraft's pixel
   font gets letter strokes of uneven width and shimmers.
4. **Weak hierarchy.** Frame, cards and empty slots are all nearly the same dark grey: the eye has nowhere
   to land. Card titles look like body text.
5. **Disabled looks broken.** A disabled button is the same image darkened to a muddy block (the grey
   "Invite", the maroon "Remove"): it reads as a rendering glitch, not "not available now".
6. **Noisy empty slots.** Thirty glossy 3D glass slots dominate the Team tab; their shiny style clashes
   with the flat panels.
7. **Harsh selection.** Selection is a plain 2-pixel white box.
8. **Selectors don't look like selectors.** The purple Singles / Level 50 buttons look like actions;
   only Find Match shows the cycle arrow.
9. **Status line** is small, grey on grey, and easy to miss.

## The redesign

**Rule 1: nothing is a picture.** Everything is drawn from rectangles on whole GUI pixels: razor-sharp at
every GUI scale and window size. The mockup textures are removed.

**Rule 2: lettering is pixel-exact.** Every text scale is rounded so that one font pixel is a whole number
of screen pixels. The title, tab names and headings are real text.

**Palette** (from the mockup, cleaned up):

| Role | Colour |
|---|---|
| Frame | `#14181E`, outline `#07090C`, top rim `#2C3540` |
| Header band | `#1A2029` → `#14181E` |
| Card | `#1B222B`, outline `#0B0E12`, top rim `#2A3440` |
| Well (slots, fields) | `#0F1318`, dark top-left, light bottom-right |
| Text / muted / faint | `#EEF2F6` / `#97A3B0` / `#5E6873` |
| Teal (tabs, accents) | `#2BB3BF`, dark `#17606A` |
| Gold (titles, selection, battle team) | `#F2C14E` |
| Green / red / purple / blue / orange / magenta buttons | `#3FA557` / `#C2403D` / `#6C4CC2` / `#2E86C1` / `#D9772A` / `#B3285A` |

**Pieces:**

- **Frame:** 1 px black outline, 1 px light rim on top, a header band with a gradient, a teal line under
  the tabs. Pixel Poké Ball and "Battle Nexus" at 2× (exact), "Nexus" in gold.
- **Tabs:** chips. Off: dark teal with muted text. Hover: lighter. On: bright teal with white text, raised
  1 px, joined to the content by a 2 px gold underline.
- **Buttons:** colour body, 1 px light top edge, 2 px darker bottom lip (depth), 1 px outline. Hover:
  brighter. Pressed (mouse down): lip gone, label 1 px lower. **Disabled:** flat slate `#262D36`, faint
  text, no lip: clearly "not now".
- **Selectors** (format, level, team pages): purple buttons with the cycle arrow (or ‹ ›) on every tab.
- **Cards:** lighter than the frame, outline plus rim, corners cut by one pixel (rounded look), titles in
  gold.
- **Slots:** sunken wells (dark top-left edge, light bottom-right) instead of glass. Empty: a faint Poké
  Ball outline. Hover: teal rim. Selected: gold rim with corner ticks. Registered: a small green check
  badge.
- **Fields:** sunken wells, hint text faint.
- **Step tracker:** pixel circles: done = green with a check, now = teal ring, waiting = grey, failed =
  red with ✕; 2 px connectors.
- **Status bar:** a sunken strip, text at 1× in full colour (green for success, red for problems).

**Checks:** offline renders of every tab at GUI scales 2 and 3 with Minecraft's own font
(`tools/ui/preview_v3.py`), compared before/after; then the same drawing in Java (`client/ui/Skin`).
