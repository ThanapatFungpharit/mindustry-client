package mindustry.client.autodrill;

import arc.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.entities.units.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.environment.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.production.*;
import mindustry.world.meta.*;

/**
 * Fills a patch of special floor with the blocks that only work on it: thermal generators and turbine
 * condensers on heat/vents, vent condensers, oil extractors, and pumps on liquid floors.
 * Blocks are found by type, so modded blocks of the same kinds work too.
 */
public class TileFill {
    /** Blocks that need a specific floor, in the order they appear in content. Filled lazily as content may not be loaded yet. */
    private static Seq<Block> blocks;

    /** All blocks this can place, regardless of the tile. */
    public static Seq<Block> blocks() {
        if (blocks == null) blocks = Vars.content.blocks().select(TileFill::needsSpecificTile);
        return blocks;
    }

    private static boolean needsSpecificTile(Block block) {
        if (!block.isVisible()) return false;
        if (block instanceof ThermalGenerator t) return t.attribute != null;
        if (block instanceof AttributeCrafter c) return c.baseEfficiency <= 0.0001f && c.attribute != null;
        if (block instanceof SolidPump s) return s.baseEfficiency <= 0.0001f && s.attribute != null;
        if (block instanceof Pump p) return !(p instanceof SolidPump);
        return false;
    }

    /** Whether [tile] is part of a patch [block] can use. */
    public static boolean canUse(Block block, Tile tile) {
        if (!block.environmentBuildable() || !block.unlockedNow()) return false;
        return qualifies(block, tile, target(block, tile));
    }

    /** The liquid a pump should pump when started on [tile], null for attribute blocks. */
    private static @Nullable Liquid target(Block block, Tile tile) {
        return block instanceof Pump && !(block instanceof SolidPump) ? tile.floor().liquidDrop : null;
    }

    private static @Nullable Attribute attribute(Block block) {
        if (block instanceof ThermalGenerator t) return t.attribute;
        if (block instanceof AttributeCrafter c) return c.attribute;
        if (block instanceof SolidPump s) return s.attribute;
        return null;
    }

    private static boolean qualifies(Block block, Tile tile, @Nullable Liquid liquid) {
        if (tile == null) return false;
        Floor floor = tile.floor();
        if (block instanceof Pump && !(block instanceof SolidPump)) return liquid != null && floor.liquidDrop == liquid;
        Attribute attr = attribute(block);
        if (attr == null || floor.attributes.get(attr) <= 0f) return false;
        return block.floating || block.placeableLiquid || !floor.isDeep(); // Block.sumAttribute ignores deep tiles
    }

    /** How good a placement at (x, y) is, 0 or less if useless. Matches the block's own efficiency calculation. */
    private static float score(Block block, int x, int y, @Nullable Liquid liquid) {
        if (block instanceof ThermalGenerator t) return t.sumAttribute(t.attribute, x, y);
        if (block instanceof AttributeCrafter c) return c.baseEfficiency + Math.min(c.maxBoost, c.boostScale * c.sumAttribute(c.attribute, x, y));
        if (block instanceof SolidPump s) return s.sumAttribute(s.attribute, x, y);
        if (block instanceof Pump) { // Pumped amount scales with the number of liquid tiles covered
            Tile tile = Vars.world.tile(x, y);
            if (tile == null) return 0f;
            int count = 0;
            for (Tile t : tile.getLinkedTilesAs(block, new Seq<>())) if (t.floor().liquidDrop == liquid) count++;
            return count;
        }
        return 0f;
    }

    public static void fill(Tile source, Block block) {
        PlacementGrid grid = new PlacementGrid(Vars.player.team());
        Liquid liquid = target(block, source);
        int maxTiles = Core.settings.getInt("autodrill-tile-max-tiles", 300);
        float minEfficiency = Core.settings.getInt("autodrill-tile-min-efficiency", 50) / 100f;

        // Flood fill the patch of usable floor
        IntSet patch = new IntSet();
        Queue<Tile> queue = new Queue<>();
        queue.addLast(source);
        patch.add(source.pos());
        while (!queue.isEmpty() && patch.size < maxTiles) {
            Tile t = queue.removeFirst();
            for (Point2 d : Geometry.d8) {
                Tile n = t.nearby(d.x, d.y);
                if (n == null || patch.contains(n.pos()) || !qualifies(block, n, liquid)) continue;
                patch.add(n.pos());
                queue.addLast(n);
            }
        }

        // Every position whose footprint touches the patch is a candidate
        int off = (block.size - 1) / 2;
        IntSet seen = new IntSet();
        Seq<Point2> candidates = new Seq<>();
        IntFloatMap scores = new IntFloatMap();
        float best = 0f;
        for (IntSet.IntSetIterator it = patch.iterator(); it.hasNext; ) {
            int p = it.next();
            int tx = Point2.x(p), ty = Point2.y(p);
            for (int dx = 0; dx < block.size; dx++) {
                for (int dy = 0; dy < block.size; dy++) {
                    int x = tx + off - dx, y = ty + off - dy;
                    int pos = Point2.pack(x, y);
                    if (!seen.add(pos) || !grid.worldValid(block, x, y)) continue; // worldValid includes the block's own floor requirement
                    float s = score(block, x, y, liquid);
                    if (s <= 0f) continue;
                    candidates.add(new Point2(x, y));
                    scores.put(pos, s);
                    best = Math.max(best, s);
                }
            }
        }
        if (candidates.isEmpty()) return;

        // Greedy packing: best spots first, ties broken by position for a regular layout
        float threshold = best * minEfficiency;
        candidates.sort((a, b) -> {
            int c = Float.compare(scores.get(b.pack(), 0f), scores.get(a.pack(), 0f));
            return c != 0 ? c : Integer.compare(a.pack(), b.pack());
        });
        Seq<BuildPlan> placed = new Seq<>();
        for (Point2 c : candidates) {
            if (scores.get(c.pack(), 0f) < threshold) break;
            grid.tryAdd(new BuildPlan(c.x, c.y, 0, block), placed);
        }

        Seq<BuildPlan> allPlans = new Seq<>(placed);
        if (block.hasPower && Core.settings.getBool("autodrill-tile-power-nodes", true)) placePowerNodes(placed, grid, patch, allPlans);

        Util.commitPlans(allPlans); // Power nodes come last so they autolink to the finished blocks
        if (Util.DEBUG) Log.info("[AutoDrill] TileFill: committed @ plans for @", allPlans.size, block.name);
    }

    /**
     * Blocks touching each other share power, so each touching group needs a power node unless one is already in laser range.
     * Nodes go next to a group, off the special floor where possible, and autolink when built.
     */
    private static void placePowerNodes(Seq<BuildPlan> placed, PlacementGrid grid, IntSet patch, Seq<BuildPlan> allPlans) {
        Block node = Blocks.powerNode.environmentBuildable() && Blocks.powerNode.unlockedNow() ? Blocks.powerNode : Blocks.beamNode;
        if (!node.environmentBuildable() || !node.unlockedNow()) return;
        // Laser nodes reach anything in a circle, beam nodes only in straight lines so give every group its own
        float range = node instanceof PowerNode p ? p.laserRange : 0f;

        Seq<BuildPlan> nodes = new Seq<>();
        IntSet grouped = new IntSet();
        for (int i = 0; i < placed.size; i++) {
            if (grouped.contains(i)) continue;
            Seq<BuildPlan> group = group(placed, i, grouped);
            if (group.contains(b -> nodes.contains(n -> inRange(n, b, range)))) continue;

            Tile spot = null;
            outer:
            for (boolean offPatch : new boolean[]{true, false}) {
                for (BuildPlan b : group) {
                    for (Tile t : Util.getNearbyTiles(b.x, b.y, b.block)) {
                        if (offPatch && patch.contains(t.pos())) continue;
                        if (!grid.canPlace(node, t.x, t.y, 0)) continue;
                        spot = t;
                        break outer;
                    }
                }
            }
            if (spot == null) continue;
            grid.tryAdd(new BuildPlan(spot.x, spot.y, 0, node), nodes);
        }
        allPlans.addAll(nodes);
    }

    /** Collects the plans touching placed[start], directly or through each other. */
    private static Seq<BuildPlan> group(Seq<BuildPlan> placed, int start, IntSet grouped) {
        Seq<BuildPlan> group = new Seq<>();
        IntSeq stack = IntSeq.with(start);
        grouped.add(start);
        while (!stack.isEmpty()) {
            BuildPlan cur = placed.get(stack.pop());
            group.add(cur);
            Rect r = Util.getBlockRect(cur.x, cur.y, cur.block);
            for (int j = 0; j < placed.size; j++) {
                if (grouped.contains(j)) continue;
                Rect o = Util.getBlockRect(placed.get(j).x, placed.get(j).y, placed.get(j).block);
                if (touches(r, o)) {
                    grouped.add(j);
                    stack.add(j);
                }
            }
        }
        return group;
    }

    /** Whether two footprints share an edge (not just a corner). */
    private static boolean touches(Rect a, Rect b) {
        boolean xOverlap = a.x < b.x + b.width && b.x < a.x + a.width;
        boolean yOverlap = a.y < b.y + b.height && b.y < a.y + a.height;
        boolean xAdjacent = a.x + a.width == b.x || b.x + b.width == a.x;
        boolean yAdjacent = a.y + a.height == b.y || b.y + b.height == a.y;
        return (xAdjacent && yOverlap) || (yAdjacent && xOverlap);
    }

    /** Same reach test as PowerNode.overlaps: the laser circle around node [n] touches the footprint of [b]. Range in tiles. */
    private static boolean inRange(BuildPlan n, BuildPlan b, float range) {
        if (range <= 0f) return false;
        Rect r = Util.getBlockRect(b.x, b.y, b.block);
        float cx = n.x + 0.5f, cy = n.y + 0.5f; // node is 1x1, footprint rect is in tile corners
        float dx = Math.max(Math.max(r.x - cx, 0f), cx - (r.x + r.width));
        float dy = Math.max(Math.max(r.y - cy, 0f), cy - (r.y + r.height));
        return dx * dx + dy * dy <= range * range;
    }
}
