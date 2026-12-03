package mindustry.client.autodrill;

import arc.Core;
import arc.math.geom.Rect;
import arc.struct.IntIntMap;
import arc.struct.ObjectIntMap;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Time;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.environment.Floor;
import mindustry.world.blocks.production.Drill;


public class OptimizationDrill {
    /** Ore dominates the score; open sides (at most 4 * size) only break ties. */
    private static final int ORE_WEIGHT = 100;
    /** Wall-clock budget for the layout search, per optimization-quality step. */
    private static final long SEARCH_MS_PER_QUALITY = 150;

    public static void fill(Tile tile, Drill drill) {
        fill(tile, drill, true);
    }

    public static void fill(Tile tile, Drill drill, boolean waterExtractorsAndPowerNodes) {
        Team team = Vars.player.team();

        // --- FIX: use correct settings key per drill type ---
        // Settings keys are: "mechanical-drill-max-tiles", "pneumatic-drill-max-tiles",
        //                     "laser-drill-max-tiles", "airblast-drill-max-tiles"
        // The original code mapped mechanicalDrill -> "laser" which was wrong.
        String drillPrefix = getDrillSettingsPrefix(drill);
        int maxTiles = Core.settings.getInt("autodrill-" + drillPrefix + "-max-tiles");

        Seq<Tile> tiles = Util.getConnectedTiles(tile, maxTiles);
        Util.expandArea(tiles, drill.size / 2);

        int minOresPerDrill = Core.settings.getInt("autodrill-" + drillPrefix + "-min-ores");

        Floor floor = tile.overlay() != Blocks.air ? tile.overlay() : tile.floor();

        ObjectMap<Tile, ObjectIntMap.Entry<Item>> tilesItemAndCount = new ObjectMap<>();
        for (Tile t : tiles) {
            tilesItemAndCount.put(t, Util.countOre(t, drill));
        }

        // Live view of the surroundings: terrain, walls, deep water and existing buildings.
        PlacementGrid grid = new PlacementGrid(team);

        // Pre-filter: only keep tiles that mine the correct resource,
        // meet minimum ore count, AND whose full footprint is placeable.
        tiles.retainAll(t -> {
            ObjectIntMap.Entry<Item> itemAndCount = tilesItemAndCount.get(t);
            if (itemAndCount == null || itemAndCount.key != floor.itemDrop || itemAndCount.value < minOresPerDrill) {
                return false;
            }
            // Requirement 4: full footprint must be buildable
            if (!grid.canPlace(drill, t.x, t.y, 0)) {
                return false;
            }
            // A drill boxed in on every side by terrain or buildings can never be
            // connected to transport, so it is not worth placing.
            return grid.openEdges(drill, t.x, t.y) > 0;
        });

        // Score: ore count first, open sides as a tie-breaker, so among equally rich
        // spots the optimizer prefers the ones that are easy to connect.
        IntIntMap scores = new IntIntMap();
        for (Tile t : tiles) {
            scores.put(t.pos(), tilesItemAndCount.get(t).value * ORE_WEIGHT + grid.openEdges(drill, t.x, t.y));
        }
        tiles.sort(t -> -scores.get(t.pos(), 0));

        // --- Dry-run phase: build plans into a temporary list ---
        Seq<BuildPlan> allPlans = new Seq<>();
        Seq<Tile> selection = new Seq<>();

        int maxTries = Core.settings.getInt("autodrill-optimization-quality", 2) * 1000;

        long deadline = Time.millis() + SEARCH_MS_PER_QUALITY * Core.settings.getInt("autodrill-optimization-quality", 2);

        recursiveMaxSearch(tiles, drill, scores, selection, new Seq<>(), 0, new Seq<>(), maxTries, 0, deadline);

        // Build drill plans, validating against each other
        Seq<BuildPlan> drillPlans = new Seq<>();
        for (Tile t : selection) {
            grid.tryAdd(new BuildPlan(t.x, t.y, 0, drill), drillPlans);
        }

        // Neighbouring drills can wall each other in. Drop the poorest enclosed drill
        // until every remaining drill has at least one open side for output.
        pruneEnclosedDrills(drillPlans, grid, tilesItemAndCount);
        allPlans.addAll(drillPlans);

        // Optional water extractors and power nodes
        if (waterExtractorsAndPowerNodes
            && Core.settings.getBool("autodrill-place-water-extractors", true)) {
            placeWaterExtractorsAndPowerNodes(drillPlans, drill, grid, allPlans);
        }

        // --- Commit phase: only now submit to the player's build queue ---
        Util.commitPlans(allPlans);

        if (Util.DEBUG) {
            Log.info("[AutoDrill] OptimizationDrill: committed " + allPlans.size
                + " plans for " + drill.name);
        }
    }

    /**
     * Recursive search for the best non-overlapping set of drill placements.
     *
     * Changed from original: uses Util.canPlaceBlock instead of raw
     * Build.validPlace, and tracks collisions via Rect overlap. This keeps
     * the optimizer's rectangle logic but ensures every candidate passed
     * the unified placement check during the pre-filter step.
     */
    private static int recursiveMaxSearch(
            Seq<Tile> tiles, Drill drill, IntIntMap scores,
            Seq<Tile> selection, Seq<Rect> rects, int sum,
            Seq<Integer> triesPerLevel, final int maxTries, final int level, final long deadline) {

        int max = sum;
        Seq<Tile> maxSelection = selection.copy();

        if (triesPerLevel.size < level + 1) {
            triesPerLevel.setSize(level + 1);
            triesPerLevel.set(level, 0);
        }

        for (Tile tile : tiles) {
            // Hard time limit so very large patches cannot freeze the game.
            // The best layout found so far is kept.
            if (Time.millis() > deadline) break;

            Rect rect = Util.getBlockRect(tile, drill);

            // Rectangle overlap against already-selected drills in this branch.
            // Placement against the world was already checked in the pre-filter.
            if (rects.isEmpty() || rects.find(r -> r.overlaps(rect)) == null) {
                int newSum = sum + scores.get(tile.pos(), 0);

                Seq<Tile> newSelection = selection.copy().add(tile);
                Seq<Rect> newRects = rects.copy().add(rect);

                int newMax = recursiveMaxSearch(tiles, drill, scores,
                    newSelection, newRects, newSum, triesPerLevel, maxTries, level + 1, deadline);

                if (newMax > max) {
                    max = newMax;
                    maxSelection = newSelection.copy();
                }

                triesPerLevel.set(level, triesPerLevel.get(level) + 1);
                if (triesPerLevel.get(level) >= maxTries / Math.pow(2, level + 1)) break;
            }
        }

        selection.clear();
        selection.addAll(maxSelection);

        return max;
    }

    /** Drills whose every side is blocked are removed, poorest first, until none remain. */
    private static void pruneEnclosedDrills(Seq<BuildPlan> drills, PlacementGrid grid,
                                            ObjectMap<Tile, ObjectIntMap.Entry<Item>> ore) {
        boolean changed = true;
        while (changed) {
            changed = false;
            BuildPlan worst = null;
            int worstOre = Integer.MAX_VALUE;
            for (BuildPlan p : drills) {
                if (grid.openEdges(p.block, p.x, p.y) > 0) continue;
                ObjectIntMap.Entry<Item> e = ore.get(p.tile());
                int count = e == null ? 0 : e.value;
                if (count < worstOre) {
                    worstOre = count;
                    worst = p;
                }
            }
            if (worst != null) {
                drills.remove(worst, true);
                grid.release(worst);
                changed = true;
                if (Util.DEBUG) Log.info("[AutoDrill] OptimizationDrill: dropped enclosed drill at " + worst.x + "," + worst.y);
            }
        }
    }

    /** True if placing a 1-tile-or-larger block at (x, y) would leave some drill with no open side. */
    private static boolean wouldEncloseDrill(Seq<BuildPlan> drills, PlacementGrid grid, BuildPlan candidate) {
        grid.reserve(candidate);
        try {
            Rect r = Util.getBlockRect(candidate.x, candidate.y, candidate.block);
            r.grow(2f); // only drills touching the candidate can be affected
            for (BuildPlan d : drills) {
                if (!r.overlaps(Util.getBlockRect(d.x, d.y, d.block))) continue;
                if (grid.openEdges(d.block, d.x, d.y) == 0) return true;
            }
            return false;
        } finally {
            grid.release(candidate);
        }
    }

    /**
     * Place water extractors and power nodes adjacent to selected drills.
     *
     * Changed from original:
     * - Uses Util.canPlaceWithoutPlanCollision instead of BuildPlan.placeable + manual rect check.
     * - Validates against the shared allPlans list so support blocks don't
     *   collide with drills or with each other.
     * - Only adds plans that actually pass validation (requirement 5).
     */
    private static void placeWaterExtractorsAndPowerNodes(
            Seq<BuildPlan> drills, Drill drill, PlacementGrid grid, Seq<BuildPlan> allPlans) {
        placeSupport(drills, drill, Blocks.waterExtractor, grid, allPlans);
        placeSupport(drills, drill, Blocks.powerNode, grid, allPlans);
    }

    /**
     * One support block per drill, on the first adjacent spot that is free and that
     * does not take the last open side of any drill (that side is needed for output).
     */
    private static void placeSupport(Seq<BuildPlan> drills, Drill drill, Block support,
                                     PlacementGrid grid, Seq<BuildPlan> allPlans) {
        for (BuildPlan d : drills) {
            Seq<Tile> nearby = Util.getNearbyTiles(d.x, d.y, drill.size, support.size);

            for (Tile n : nearby) {
                BuildPlan plan = new BuildPlan(n.x, n.y, 0, support);
                if (!grid.canPlace(plan) || wouldEncloseDrill(drills, grid, plan)) continue;
                grid.tryAdd(plan, allPlans);
                break;
            }
        }
    }

    /**
     * Return the correct settings key prefix for a drill.
     *
     * FIX: The original code used:
     *   (drill == Blocks.mechanicalDrill ? "laser" : "airblast") + "-drill-max-tiles"
     * which mapped mechanicalDrill to "laser-drill-max-tiles" — clearly wrong.
     * The settings UI registers keys like "mechanical-drill-max-tiles".
     */
    private static String getDrillSettingsPrefix(Drill drill) {
        if (drill == Blocks.mechanicalDrill) return "mechanical";
        if (drill == Blocks.pneumaticDrill)  return "pneumatic";
        if (drill == Blocks.laserDrill)      return "laser";
        if (drill == Blocks.blastDrill)      return "airblast";
        // Impact and eruption drills share the airblast settings in the original
        // mod since they don't have dedicated settings entries.
        if (drill == Blocks.impactDrill)     return "airblast";
        if (drill == Blocks.eruptionDrill)   return "airblast";
        return "airblast"; // fallback
    }
}
