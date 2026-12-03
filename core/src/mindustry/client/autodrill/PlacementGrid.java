package mindustry.client.autodrill;

import arc.math.geom.Point2;
import arc.struct.IntMap;
import arc.struct.IntSet;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.world.Block;
import mindustry.world.Tile;

/**
 * Live occupancy model for a single AutoDrill run.
 *
 * Combines what is already in the world (terrain, walls, deep water, buildings,
 * map bounds, via {@link Util#canPlaceBlock}) with every footprint this run has
 * already accepted. Each accepted plan immediately becomes an obstacle for later
 * placement and routing decisions, so the planner adapts as the layout grows.
 *
 * World checks are cached per block and tile because routers query the same
 * tiles many times.
 */
final class PlacementGrid {
    final Team team;

    private final IntSet reserved = new IntSet();
    private final ObjectMap<Block, IntMap<Boolean>[]> worldCache = new ObjectMap<>();

    PlacementGrid(Team team) {
        this.team = team;
    }

    /** A 1x1 block usable on the current planet, used to probe whether a tile is open ground. */
    static Block probeBlock() {
        return Blocks.copperWall.environmentBuildable() ? Blocks.copperWall : Blocks.berylliumWall;
    }

    boolean isReserved(int x, int y) {
        return reserved.contains(Point2.pack(x, y));
    }

    boolean footprintReserved(Block block, int x, int y) {
        int off = (block.size - 1) / 2;
        for (int dx = 0; dx < block.size; dx++) {
            for (int dy = 0; dy < block.size; dy++) {
                if (reserved.contains(Point2.pack(x - off + dx, y - off + dy))) return true;
            }
        }
        return false;
    }

    /** World-only check (terrain, buildings, bounds), cached per block, rotation and tile. */
    @SuppressWarnings("unchecked")
    boolean worldValid(Block block, int x, int y, int rotation) {
        IntMap<Boolean>[] byRotation = worldCache.get(block);
        if (byRotation == null) worldCache.put(block, byRotation = new IntMap[4]);
        int r = block.rotate ? (rotation & 3) : 0;
        if (byRotation[r] == null) byRotation[r] = new IntMap<>();
        int key = Point2.pack(x, y);
        Boolean cached = byRotation[r].get(key);
        if (cached == null) {
            cached = Util.canPlaceBlock(block, team, x, y, r);
            byRotation[r].put(key, cached);
        }
        return cached;
    }

    boolean worldValid(Block block, int x, int y) {
        return worldValid(block, x, y, 0);
    }

    /** Whether the block fits both the world and everything planned so far. */
    boolean canPlace(Block block, int x, int y, int rotation) {
        return !footprintReserved(block, x, y) && worldValid(block, x, y, rotation);
    }

    boolean canPlace(BuildPlan plan) {
        return canPlace(plan.block, plan.x, plan.y, plan.rotation);
    }

    /** A single tile that a 1x1 transport or support block could occupy. */
    boolean isOpen(int x, int y) {
        return !isReserved(x, y) && worldValid(probeBlock(), x, y);
    }

    void reserve(Block block, int x, int y) {
        int off = (block.size - 1) / 2;
        for (int dx = 0; dx < block.size; dx++) {
            for (int dy = 0; dy < block.size; dy++) {
                reserved.add(Point2.pack(x - off + dx, y - off + dy));
            }
        }
    }

    void reserve(BuildPlan plan) {
        reserve(plan.block, plan.x, plan.y);
    }

    void release(BuildPlan plan) {
        int off = (plan.block.size - 1) / 2;
        for (int dx = 0; dx < plan.block.size; dx++) {
            for (int dy = 0; dy < plan.block.size; dy++) {
                reserved.remove(Point2.pack(plan.x - off + dx, plan.y - off + dy));
            }
        }
    }

    /** Validate, then add and reserve. Returns false (and changes nothing) if blocked. */
    boolean tryAdd(BuildPlan plan, Seq<BuildPlan> plans) {
        if (!canPlace(plan)) return false;
        plans.add(plan);
        reserve(plan);
        return true;
    }

    /**
     * Number of open tiles on the outer edge of a block footprint, i.e. sides
     * where a conveyor, bridge or support block could still attach.
     */
    int openEdges(Block block, int x, int y) {
        int count = 0;
        for (Tile t : Util.getNearbyTiles(x, y, block.size)) {
            if (isOpen(t.x, t.y)) count++;
        }
        return count;
    }

    /**
     * Try the requested position first, then nearby positions along the given
     * offsets, returning the first plan that fits. Used to step around obstacles
     * instead of silently dropping a block.
     */
    BuildPlan placeNear(Block block, int x, int y, int rotation, Point2[] offsets, Seq<BuildPlan> plans) {
        BuildPlan plan = new BuildPlan(x, y, rotation, block);
        if (tryAdd(plan, plans)) return plan;
        for (Point2 o : offsets) {
            if (Vars.world.tile(x + o.x, y + o.y) == null) continue;
            plan = new BuildPlan(x + o.x, y + o.y, rotation, block);
            if (tryAdd(plan, plans)) return plan;
        }
        return null;
    }
}
