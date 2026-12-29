# Auto Transfer Priority Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Auto transfer serves low turrets in a fight first, then other empty buildings, then buildings that still run.

**Architecture:** Every `Demand` in `AutoTransfer` gets a level. Trips, deposits and containers are compared by level first and by the existing score only within a level. The scan that gathers demands is separated from acting on them, so that emptying full buildings can yield to a turret in a fight.

**Tech Stack:** Kotlin in `core/src`, JUnit 5 tests in `tests/src/test/java/client`, Gradle.

**Spec:** `docs/superpowers/specs/2026-12-28-auto-transfer-priority-design.md`

## Global Constraints

- Level 1: an item turret that can't fire or is under 25% ammo, with an enemy unit it can hit within its range plus 8 tiles. Level 2: any other building that can't run its next cycle for lack of the item. Level 3: the rest.
- A building that couldn't run anyway (disabled, output full) is level 3.
- `autotransfer-mintransfertotal` applies to level 3 only. `autotransfer-mintransfer` applies to every level, as now.
- Only level 1 may use the core reserve (`autotransfer-mincoreitems`).
- No new settings. Nuclear reactors and boosters stay excluded.
- The existing auto transfer tests pass unchanged, apart from the `FakeActor` fix in Task 2.
- The working tree holds unrelated uncommitted work (proxy, focus keys, Ctrl+F). Don't touch it, and don't commit unless the user asks: each task ends with passing tests instead of a commit.
- Mindustry code style. Comments only where the code can't say it.
- Test command, called TEST below: `./gradlew tests:test --offline --tests 'client.HelperBotTests' --tests 'client.ClientToolsTests'`

## Review Focus

1. Fill Target set to 0%: a low turret in a fight still gets ammo (Task 2).
2. No core in range, only containers: the container that has the ammo is used (Task 2).
3. Another player or bot already brings the turret enough ammo: this one serves something else (Task 2).
4. A turret switched off by logic doesn't hold up everything else (Task 2).
5. A turret in a fight whose ammo isn't available, while carrying factory items: they are delivered, not sent back to the core (Task 4).

---

### Task 1: Spotting enemies near a turret

**Files:**
- Modify: `core/src/mindustry/client/utils/Threats.kt`
- Test: `tests/src/test/java/client/HelperBotTests.kt`

**Interfaces:**
- Produces: `fun BaseTurretBuild.enemyNear(margin: Float): Boolean`, margin in world units.

- [ ] **Step 1: Write the failing test**, using the existing `place` and `enemy` helpers

```kotlin
@Test fun turretKnowsWhenAnEnemyItCanHitIsNear() {
    val duo = place(Blocks.duo, 10, 10) as BaseTurret.BaseTurretBuild // Range 13.75 tiles
    val hail = place(Blocks.hail, 12, 10) as BaseTurret.BaseTurretBuild // Only targets ground
    assertFalse(duo.enemyNear(8f * tilesize))
    enemy(UnitTypes.flare, 10, 30)
    assertTrue(duo.enemyNear(8f * tilesize)) // Out of range, but within the margin
    assertFalse(duo.enemyNear(5f * tilesize))
    assertFalse(hail.enemyNear(8f * tilesize)) // In range, but it can't hit aircraft
    enemy(UnitTypes.dagger, 10, 20)
    assertTrue(hail.enemyNear(8f * tilesize))
}
```

- [ ] **Step 2:** Run TEST. Expected: compilation fails, `enemyNear` is unresolved.
- [ ] **Step 3: Implement `enemyNear`** with `Units.closestEnemy(team, x, y, range() + margin)` and `Unit.checkTarget(targetAir(), targetGround())`. `closestEnemy` already ignores units hidden by fog. Don't use the turret's `target`: it has none without ammo.
- [ ] **Step 4:** Run TEST. Expected: PASS.

---

### Task 2: Levels decide what is served

**Files:**
- Modify: `core/src/mindustry/client/utils/AutoTransfer.kt` (`Demand`, `transfer`, `bestContainer`, `planTrip`, `processTransferTarget`, `addDemand`)
- Test: `tests/src/test/java/client/HelperBotTests.kt`

**Interfaces:**
- Consumes: `BaseTurretBuild.enemyNear(margin: Float): Boolean`
- Produces, all private in `AutoTransfer.kt`:
  - `enum class Level { FIGHT, EMPTY, TOP_UP }`, most important first
  - constants `LOW_AMMO = 0.25F` and `FIGHT_MARGIN = 8F * tilesize`
  - `Demand.level: Level`
  - `bestLevel: Level?`, the level of `bestTrip`, null without a trip

- [ ] **Step 1: Let the fake actor load turrets.** In `HelperBotTests.FakeActor.transferInventory`, use `build.handleStack(unit.item(), n, unit)` when `build` is an `ItemTurretBuild`, and keep `items.add` otherwise.
- [ ] **Step 2: Write the failing tests**

```kotlin
/** A core at 20, 10 holding [items]. */
private fun core(vararg items: Pair<Item, Int>) = place(Blocks.coreShard, 20, 10).also { c -> items.forEach { c.items.add(it.first, it.second) } }
/** A salvo at 10, 10 with 5 of 30 ammo, or none. */
private fun salvo(empty: Boolean = false) = place(Blocks.salvo, 10, 10).also { if (!empty) it.handleStack(Items.copper, 1, null) }
private fun firstTaken(): Item? { transfer.update(); return actor.taken.firstOrNull()?.second }

@Test fun lowTurretInAFightComesFirst() {
    core(Items.coal to 1000, Items.graphite to 1000)
    salvo(); place(Blocks.multiPress, 14, 10) // Empty, takes 20 coal
    enemy(UnitTypes.dagger, 10, 20)
    assertEquals(Items.graphite, firstTaken())
}

@Test fun lowTurretWaitsWithoutAFight() { /* same without the enemy */ assertEquals(Items.coal, firstTaken()) }

@Test fun aircraftDontCountForGroundTurrets() {
    core(Items.coal to 1000, Items.graphite to 1000)
    place(Blocks.hail, 10, 10); place(Blocks.multiPress, 14, 10)
    enemy(UnitTypes.flare, 10, 20)
    assertEquals(Items.coal, firstTaken())
}

@Test fun loneEmptySalvoGetsAmmo() { core(Items.graphite to 1000); salvo(empty = true); assertEquals(Items.graphite, firstTaken()) }

@Test fun emptyComesBeforeToppingUp() {
    core(Items.coal to 1000, Items.graphite to 1000)
    place(Blocks.duo, 10, 10)
    place(Blocks.multiPress, 14, 10).items.add(Items.coal, 7) // Runs, but takes 13 more
    assertEquals(Items.graphite, firstTaken())
}

@Test fun factoriesAreSuppliedWithoutAmmo() { /* first test's setup, core with coal only */ assertEquals(Items.coal, firstTaken()) }
@Test fun fillTargetDoesNotStarveAFight() { AutoTransfer.satisfiedFill = 0f; /* first test's setup */ assertEquals(Items.graphite, firstTaken()) }
@Test fun turretServedByOthersIsLeftToThem() {
    /* first test's setup, then: */ TransferPlanner.plan(Any(), salvo, Items.graphite, 7)
    assertEquals(Items.coal, firstTaken())
}
@Test fun disabledTurretHoldsNothingUp() { /* first test's setup, then: */ salvo.enabled = false; assertEquals(Items.coal, firstTaken()) }

@Test fun takesAmmoFromTheContainerThatHasIt() { // No core
    salvo(); place(Blocks.multiPress, 14, 10); enemy(UnitTypes.dagger, 10, 20)
    container(10, 14, Items.coal); val ammo = container(10, 6, Items.graphite)
    transfer.update()
    assertSame(ammo, actor.taken[0].first)
}
```

- [ ] **Step 3:** Run TEST. Expected: these fail: `lowTurretInAFightComesFirst`, `loneEmptySalvoGetsAmmo`, `emptyComesBeforeToppingUp`, `fillTargetDoesNotStarveAFight`, `takesAmmoFromTheContainerThatHasIt`. The others guard behavior that already holds.
- [ ] **Step 4: Assign levels** in `processTransferTarget`.
  - Turret: `TOP_UP` if not `enabled`; `FIGHT` if (`totalAmmo < ammoPerShot` or below `LOW_AMMO` of `maxAmmo`) and `enemyNear(FIGHT_MARGIN)`; `EMPTY` if `totalAmmo < ammoPerShot`; else `TOP_UP`.
  - Others: `EMPTY` if `active` and `current < perUse`, else `TOP_UP`.
  - The urgency of a `FIGHT` demand is at least `1 - fill`, so that Fill Target can't turn it into 0.
- [ ] **Step 5: Compare by level.**
  - `planTrip` sorts candidates by level, then by the present order. The trip's level is that of its first stop, and its value sums only the stops of that level, divided by their number.
  - `transfer` picks the trip with the best level, then value. An item skips the `minTransferTotal` check when one of its requestable demands is above `TOP_UP`.
  - Depositing carried items and `bestContainer` also compare level first, then value. For a container, the level is the best one it has items for.
- [ ] **Step 6:** Run TEST. Expected: PASS.

---

### Task 3: Turrets in a fight may use the core reserve

**Files:**
- Modify: `core/src/mindustry/client/utils/AutoTransfer.kt` (`transfer`, `planTrip`, the `requestable` check for turrets)
- Modify: `core/assets/bundles/bundle.properties`
- Test: `tests/src/test/java/client/HelperBotTests.kt`

**Interfaces:**
- Consumes: `Level`, `Demand.level`
- Produces: `planTrip(item: Item, cap: Int, spare: Int): Float`, where `cap` ignores the reserve and `spare` is what is available above it, both counting carried items of the same kind

- [ ] **Step 1: Write the failing tests** (the reserve defaults to 100)

```kotlin
@Test fun onlyAFightUsesTheReserve() {
    core(Items.graphite to 50); salvo(empty = true)
    assertNull(firstTaken())
    enemy(UnitTypes.dagger, 10, 20)
    assertEquals(Items.graphite, firstTaken())
}

@Test fun othersOnTheTripLeaveTheReserveAlone() {
    core(Items.graphite to 50); salvo(empty = true)
    place(Blocks.hail, 14, 10); enemy(UnitTypes.flare, 10, 20) // Hail can't hit it: level 2
    transfer.update()
    assertEquals(7, actor.taken[0].third) // The salvo's share only
}
```

- [ ] **Step 2:** Run TEST. Expected: both fail, nothing is taken.
- [ ] **Step 3: Implement.** A `FIGHT` demand is requestable when the source has at least `minTransfer` of the item. In `planTrip`, a `FIGHT` stop gets up to what is left of `cap`; any other stop gets at most `spare` minus what the trip already carries, and is skipped if that is below `minTransfer`.
- [ ] **Step 4: Update the descriptions** in `bundle.properties`:

```properties
client.setting.autotransfer-mincoreitems.description = Leave at least this many of each item in the core, except for turrets that are low on ammo with enemies near
client.setting.autotransfer-mintransfertotal.description = Only top up buildings when those in range need at least this many of an item in total. Empty buildings are always supplied
```

- [ ] **Step 5:** Run TEST. Expected: PASS.

---

### Task 4: Carried items and emptying make way

**Files:**
- Modify: `core/src/mindustry/client/utils/AutoTransfer.kt` (`update`, `transfer`, `drain`)
- Test: `tests/src/test/java/client/HelperBotTests.kt`

**Interfaces:**
- Consumes: `Level`, `bestLevel`, `bestTrip`
- Produces: `gather(): Boolean`, which collects demands and plans `bestTrip`, and returns false when transfers aren't allowed right now (the `MinePath` check); `transfer()` only acts on the result

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun carriedItemsArePutAwayForAFight() {
    val home = core(Items.graphite to 1000)
    salvo(); place(Blocks.multiPress, 14, 10).items.add(Items.coal, 10) // Takes 10 of the 30
    enemy(UnitTypes.dagger, 10, 20); actor.unit.addItem(Items.coal, 30)
    repeat(2) { transfer.update() }
    assertSame(home, actor.deposits_[0])
    assertEquals(Items.graphite, actor.taken[0].second)
}

@Test fun carriedItemsGoToABuildingThatTakesThemAll() {
    /* same, with an empty press and 15 coal carried */
    assertSame(press, actor.deposits_[0])
    assertEquals(Items.graphite, actor.taken[0].second)
}

@Test fun carriedItemsAreDeliveredWithoutAmmo() {
    /* first test's setup, core without graphite */
    transfer.update()
    assertSame(press, actor.deposits_[0])
}

@Test fun fightComesBeforeEmptyingBuildings() {
    AutoTransfer.drain = true
    core(Items.graphite to 1000); salvo(); enemy(UnitTypes.dagger, 10, 20)
    place(Blocks.siliconSmelter, 14, 10).let { it.items.add(Items.silicon, it.block.itemCapacity) }
    assertEquals(Items.graphite, firstTaken())
}
```

- [ ] **Step 2:** Run TEST. Expected: `carriedItemsArePutAwayForAFight` and `fightComesBeforeEmptyingBuildings` fail.
- [ ] **Step 3: Split `gather()` out of `transfer()`** and call it before draining. `update` skips `drain()` when `gather()` returned true and `bestLevel` is `FIGHT`; otherwise draining and transferring take turns as now. `drain()` needs its own count array, because it would otherwise wipe the counts `gather()` just made.
- [ ] **Step 4: Put carried items away.** When `bestLevel` is above the best level the carried item can be deposited for, and the trip is for another item: deposit into the highest-scoring building that takes all of it, else into the source if it accepts any. If neither works, deposit as before. Set `justTransferred` as the existing "put it back" step does.
- [ ] **Step 5:** Run TEST. Expected: PASS.
- [ ] **Step 6: Run everything.** `./gradlew tests:test desktop:dist --offline --parallel`. Expected: BUILD SUCCESSFUL.
- [ ] **Step 7: Check in the game.** In a custom game with waves, stand between a core, an empty Salvo and an empty factory with auto transfer on (Shift+X). When enemies approach, the Salvo is filled first.
