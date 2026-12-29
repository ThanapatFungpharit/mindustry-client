# Auto transfer: serve the important buildings first

Status: waiting for approval. Size: small change.

## Why

Auto transfer sometimes leaves what matters without items. The case to fix: turrets sit empty during an attack while it
keeps topping up buildings that are already running.

The cause is in `AutoTransfer.kt`. Needs are compared by `urgency * amount * weight`, so a large delivery beats an urgent
small one, and turret ammo has half the weight. Items that nearby buildings need fewer than 10 of in total
(`autotransfer-mintransfertotal`) are never fetched, so a lone empty Salvo (6 or 7 of any ammo) gets nothing. The core
reserve (`autotransfer-mincoreitems`, 100) has no exceptions.

## Goals

- A turret that is low on ammo in a fight is always served before anything else in range.
- Any other empty building is served before one that still runs.
- Small needs of empty buildings are no longer skipped.
- Helper bots follow the same order.

## Non-goals

- Flying to turrets out of range. Auto transfer only reaches 27.5 tiles around the unit; the refill run and feed zones do the rest.
- Marking buildings as important by hand.
- New settings.
- Nuclear reactors and boosters, which auto transfer leaves alone on purpose.

## Approaches

- **A. Strict levels (picked).** Every need gets a level, and a lower one never beats a higher one. Factories in range wait
  while turrets are being supplied. Picked because only this guarantees the order without any setup.
- **B. Adjust the scores.** The smallest change, but a big enough factory delivery can still win.
- **C. The player marks buildings.** Exact, but has to be done on every map and misses forgotten turrets.

## Design

### Levels

| Level | Need |
|-------|------|
| 1 | An item turret that can't fire or is under 25% ammo, with an enemy near its range |
| 2 | Any other building that can't run its next cycle for lack of the item, including empty turrets with no enemy near |
| 3 | Everything else that auto transfer supplies today |

- "Enemy near its range" means an enemy unit within the turret's range plus 8 tiles, so ammo arrives before the fight does.
  Only units the turret can hit count: a turret that only targets ground ignores aircraft. Units hidden by fog don't count.
  Turrets without ammo don't look for targets, so this can't use the turret's own target.
- A building that couldn't run anyway (disabled, or its output is full) stays at level 3 even when empty.
- Within a level, the current scoring decides.

### Choosing a trip

- The item whose trip serves the highest level wins. Between trips of the same level, the score counts only the stops of that level.
- Space left over goes to lower-level buildings that need the same item.
- If nothing can be done for a level (no ammo in the core, nothing accepts it), the next level is served. It never waits.
- The minimum trip of 10 items applies to level 3 only. The minimum deposit stays as it is.

### Core reserve

- Level 1 may take from the reserve. Lower-level stops on the same trip only get what is above it.
- Levels 2 and 3 leave the reserve alone, as now.

### Carried items

- When a trip for a higher level is possible than what the carried items can serve, they are put away with one deposit:
  into a building that needs them and takes all of them, otherwise into the core or container it takes from. The deposit
  limit makes both cost the same.
- If neither takes them, they go to the building they help most, as now.
- Emptying full buildings doesn't start while there is a level 1 need that can be served.

### Settings text

The descriptions of Core Reserve and Minimum Trip in `bundle.properties` get the exceptions above.

## Tests

In `HelperBotTests.kt`, with its fake actor. One each for:

1. A low turret with an enemy near is served before a factory that takes far more.
2. The same turret without an enemy near doesn't count as level 1.
3. A ground-only turret ignores an aircraft.
4. A lone empty Salvo gets ammo.
5. An empty building is served before topping up a running one.
6. Level 1 uses the core reserve; level 2 doesn't.
7. Carried items are put away for a level 1 need, then ammo is fetched.
8. With no ammo available, factories are still supplied.

The existing auto transfer tests have to pass unchanged.

## My calls

The 25% limit, the 8 extra tiles, ignoring enemies hidden by fog, putting carried items into a building that takes all of
them, and not starting to empty full buildings during level 1.

## Left to the builder

How levels are stored and compared, and how the code is split up.
