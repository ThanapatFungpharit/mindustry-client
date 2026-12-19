package mindustry.client.autodrill;

import arc.Core;
import arc.math.Mathf;
import arc.math.geom.Point2;
import arc.struct.IntIntMap;
import arc.struct.IntMap;
import arc.struct.IntSeq;
import arc.struct.IntSet;
import arc.struct.ObjectIntMap;
import arc.struct.ObjectMap;
import arc.struct.Queue;
import arc.struct.Seq;
import arc.util.Log;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.Tile;
import mindustry.world.blocks.distribution.BufferedItemBridge;
import mindustry.world.blocks.distribution.ItemBridge;
import mindustry.world.blocks.production.Drill;

import java.util.InputMismatchException;


public class BridgeDrill {
    /**
     * Positions of bridges this tool queued. When the player finishes one, ItemBridge.playerPlaced would link the
     * last unlinked bridge the player built into it (vanilla drag-placement convenience), hooking unrelated bridges
     * into the layout. Those bridges already carry their own link, so the auto-link is skipped for them.
     */
    public static final IntSet placedBridges = new IntSet();

    /** @return whether the bridge at [pos] was queued by this tool; forgets it, as the check runs once per build */
    public static boolean consumePlacedBridge(int pos) {
        return placedBridges.remove(pos);
    }

    public static void fill(Tile tile, Drill drill, Direction direction) {
        if (drill.size != 2) throw new InputMismatchException("Drill must have a size of 2");

        int maxTiles = Core.settings.getInt(
            "autodrill-" + (drill == Blocks.mechanicalDrill ? "mechanical" : "pneumatic") + "-max-tiles");

        Seq<Tile> tiles = Util.getConnectedTiles(tile, maxTiles);
        Util.expandArea(tiles, drill.size / 2);
        placeDrillsAndBridges(tile, tiles, drill, direction);
    }

    private static void placeDrillsAndBridges(Tile source, Seq<Tile> tiles, Drill drill, Direction direction) {
        Team team = Vars.player.team();
        ItemBridge bridge = (ItemBridge) Blocks.itemBridge;
        int range = bridge.range;
        PlacementGrid grid = new PlacementGrid(team);

        Seq<Tile> drillTiles = tiles.select(BridgeDrill::isDrillTile);

        int minOresPerDrill = Core.settings.getInt(
            "autodrill-" + (drill == Blocks.blastDrill ? "airblast"
                : (drill == Blocks.laserDrill ? "laser"
                    : (drill == Blocks.pneumaticDrill ? "pneumatic" : "mechanical")))
            + "-min-ores");

        // --- Phase 1: drills (correct resource, enough ore, footprint free) ---
        Seq<BuildPlan> drillPlans = new Seq<>();
        IntIntMap drillOres = new IntIntMap(); // drill pos -> ore tiles under it; output rate is proportional, as every drill mines the same item
        for (Tile t : drillTiles) {
            ObjectIntMap.Entry<Item> itemAndCount = Util.countOre(t, drill);
            if (itemAndCount == null || itemAndCount.key != source.drop() || itemAndCount.value < minOresPerDrill) continue;
            if (grid.tryAdd(new BuildPlan(t.x, t.y, 0, drill), drillPlans)) drillOres.put(t.pos(), itemAndCount.value);
        }
        if (drillPlans.isEmpty()) return;

        // --- Phase 2: bridge candidates ---
        // Each drill prefers its regular grid bridge spots (x % 3 == 0 && y % 3 == 0).
        // If every grid spot next to it is blocked by terrain or buildings, any open
        // edge tile is used as a fallback so the drill can still be connected.
        IntSet nodes = new IntSet();
        ObjectMap<BuildPlan, IntSeq> drillOutputs = new ObjectMap<>();
        for (BuildPlan dp : drillPlans) {
            IntSeq outputs = new IntSeq();
            Seq<Tile> edges = Util.getNearbyTiles(dp.x, dp.y, drill);
            for (Tile n : edges) {
                if (isBridgeTile(n) && grid.canPlace(bridge, n.x, n.y, 0)) outputs.add(n.pos());
            }
            if (outputs.isEmpty()) {
                for (Tile n : edges) {
                    if (grid.canPlace(bridge, n.x, n.y, 0)) outputs.add(n.pos());
                }
            }
            for (int i = 0; i < outputs.size; i++) nodes.add(outputs.get(i));
            drillOutputs.put(dp, outputs);
        }
        // Free grid spots inside the patch act as relays across gaps and obstacles.
        for (Tile t : tiles) {
            if (isBridgeTile(t) && grid.canPlace(bridge, t.x, t.y, 0)) nodes.add(t.pos());
        }
        if (nodes.isEmpty()) return;

        // --- Phase 3: outlets ---
        // One bridge chain moves only so many items per second. If the drills would mine more than that, the patch is
        // split along the output side into groups of equal output, each with its own outlet (when enabled).
        int outletCount = outletCount(drillOres, drill, source.drop(), bridge);
        IntSeq outlets = findOutlets(nodes, drillPlans, drillOres, direction, grid, range, outletCount);
        if (outlets.isEmpty()) {
            Log.warn("[AutoDrill] BridgeDrill: no free outlet tile toward @", direction);
            return;
        }
        IntSet outletSet = new IntSet();
        IntSet roots = new IntSet();
        for (int i = 0; i < outlets.size; i++) {
            nodes.add(outlets.get(i));
            outletSet.add(outlets.get(i));
            roots.add(outlets.get(i));
        }
        if (Util.DEBUG) Log.info("[AutoDrill] BridgeDrill: " + outlets.size + "/" + outletCount + " outlets");

        // Existing bridges of our team near the patch can also take items. Off by default: any bridge in line would do,
        // including ones of unrelated lines, so the layout would feed into bridges the player never meant to use.
        // Each existing bridge belongs to a chain (keyed by the bridge the chain ends at) with a spare capacity, in ore
        // tiles of this drill type, so the new drills never push a chain past what one bridge line can carry.
        IntIntMap chainOf = new IntIntMap(); // existing root -> chain end
        IntIntMap chainBudget = new IntIntMap(); // chain end -> ore tiles it can still take
        if (Core.settings.getBool("autodrill-link-existing-bridges", false)) {
            addExistingBridges(nodes, roots, team, range, drill, source.drop(), bridge, chainOf, chainBudget);
        }

        // --- Phases 4 and 5: route, then drop any existing chain the drills would overload and route again ---
        Routing r;
        while (true) {
            r = route(drillPlans, drillOutputs, drillOres, nodes, roots, drill, range);
            IntIntMap chainLoad = new IntIntMap();
            for (IntIntMap.Entry e : chainOf) chainLoad.increment(e.value, r.load.get(e.key, 0));
            boolean overloaded = false;
            for (IntIntMap.Entry e : chainLoad) {
                if (e.value <= chainBudget.get(e.key, 0)) continue;
                overloaded = true;
                if (Util.DEBUG) Log.info("[AutoDrill] BridgeDrill: existing chain ending at " + Point2.unpack(e.key) + " would carry "
                    + e.value + " ore tiles of output, only " + chainBudget.get(e.key, 0) + " fit; not using it");
                IntSeq banned = new IntSeq();
                for (IntIntMap.Entry c : chainOf) if (c.value == e.key) banned.add(c.key);
                for (int i = 0; i < banned.size; i++) {
                    nodes.remove(banned.get(i));
                    roots.remove(banned.get(i));
                    chainOf.remove(banned.get(i), 0);
                }
            }
            if (!overloaded) break;
        }
        Seq<BuildPlan> allPlans = r.plans;
        IntIntMap parent = r.parent, depth = r.depth;
        int dropped = r.dropped;

        // Collect the bridges along each kept drill's route; existing bridges are roots but are not re-placed
        IntSet used = new IntSet();
        for (IntMap.Entry<IntSeq> e : r.blockedDirs) {
            for (int p = e.key; p != -1; p = parent.get(p, -1)) {
                if (roots.contains(p)) {
                    if (outletSet.contains(p)) used.add(p);
                    break;
                }
                if (!used.add(p)) break; // rest of this route is already collected
            }
        }
        if (allPlans.isEmpty()) {
            Log.warn("[AutoDrill] BridgeDrill: no drill could be connected to an outlet");
            return;
        }

        // Bridges closest to the outlet first, matching the original build order.
        IntSeq usedSorted = new IntSet.IntSetIterator(used).toArray();
        usedSorted.sort();
        Seq<Integer> order = new Seq<>();
        for (int i = 0; i < usedSorted.size; i++) order.add(usedSorted.get(i));
        order.sort(p -> depth.get(p, 0));

        for (int p : order) {
            if (roots.contains(p) && !outletSet.contains(p)) continue; // existing bridge, leave as is
            int x = Point2.x(p), y = Point2.y(p);
            Point2 config;
            if (outletSet.contains(p)) {
                config = new Point2();
            } else {
                int target = parent.get(p);
                config = new Point2(Point2.x(target) - x, Point2.y(target) - y);
            }
            BuildPlan plan = new BuildPlan(x, y, 0, Blocks.itemBridge, config);
            if (!grid.tryAdd(plan, allPlans) && Util.DEBUG) {
                Log.info("[AutoDrill] BridgeDrill: bridge at (" + x + "," + y + ") became blocked");
            }
        }

        // --- Commit phase ---
        for (BuildPlan plan : allPlans) {
            if (plan.block == Blocks.itemBridge) placedBridges.add(Point2.pack(plan.x, plan.y));
        }
        Util.commitPlans(allPlans);

        if (Util.DEBUG) {
            Log.info("[AutoDrill] BridgeDrill: committed " + allPlans.size + " plans, dropped "
                + dropped + " unreachable drills");
        }
    }

    private static class Routing {
        final IntIntMap parent = new IntIntMap(), depth = new IntIntMap();
        final IntIntMap load = new IntIntMap(); // node -> ore tiles of the drills whose items pass through it
        final IntMap<IntSeq> blockedDirs = new IntMap<>(); // output node -> directions toward the drills it serves
        final Seq<BuildPlan> plans = new Seq<>(); // the drills that reach a root
        int dropped;
    }

    private static Routing route(Seq<BuildPlan> drillPlans, ObjectMap<BuildPlan, IntSeq> drillOutputs, IntIntMap drillOres,
                                 IntSet nodes, IntSet roots, Drill drill, int range) {
        Routing r = new Routing();
        IntIntMap parent = r.parent, depth = r.depth;

        // Phase 4: bridges hop over anything, so the graph links any two nodes in line within range. BFS gives each
        // node the fewest-hop route to a root; nodes it cannot reach are dropped instead of being placed as dead ends.
        Queue<Integer> queue = new Queue<>();
        for (IntSet.IntSetIterator it = new IntSet.IntSetIterator(roots); it.hasNext; ) {
            int root = it.next();
            depth.put(root, 0);
            queue.addLast(root);
        }
        while (!queue.isEmpty()) {
            int cur = queue.removeFirst();
            int cx = Point2.x(cur), cy = Point2.y(cur);
            int curDepth = depth.get(cur, 0);
            for (Direction dir : Direction.values()) {
                // nearest node first: shorter links, more regular layout
                for (int dist = 1; dist <= range; dist++) {
                    int n = Point2.pack(cx + dir.p.x * dist, cy + dir.p.y * dist);
                    if (!nodes.contains(n) || depth.containsKey(n)) continue;
                    depth.put(n, curDepth + 1);
                    parent.put(n, cur);
                    queue.addLast(n);
                }
            }
        }

        // Phase 5: keep drills that reach a root, and only the bridges they use.
        // A linked bridge refuses items coming from the side it links toward (ItemBridge.checkAccept),
        // so a drill's output bridge must not link across that drill. The BFS parent ignores drills,
        // so each output gets a parent (any reached node with a lower depth, which keeps the network
        // acyclic) whose direction is allowed for every drill that feeds it.
        for (BuildPlan dp : drillPlans) {
            IntSeq outputs = drillOutputs.get(dp);
            int best = -1, bestDepth = Integer.MAX_VALUE, bestParent = -1;
            for (int i = 0; i < outputs.size; i++) {
                int o = outputs.get(i);
                int d = depth.get(o, -1);
                if (d < 0 || d >= bestDepth || roots.contains(o)) continue;
                int toDrill = directionToward(o, dp, drill);
                int p = findParent(o, toDrill, r.blockedDirs.get(o), nodes, depth, parent.get(o, -1), range);
                if (p == -1) continue;
                best = o;
                bestDepth = d;
                bestParent = p;
            }
            if (best == -1) {
                r.dropped++;
                continue;
            }
            r.plans.add(dp);
            parent.put(best, bestParent);
            r.load.increment(best, drillOres.get(Point2.pack(dp.x, dp.y), 1));
            IntSeq blocked = r.blockedDirs.get(best);
            if (blocked == null) r.blockedDirs.put(best, blocked = new IntSeq());
            int toDrill = directionToward(best, dp, drill);
            if (toDrill != -1 && !blocked.contains(toDrill)) blocked.add(toDrill);
        }

        balanceLoad(r.load, parent, depth, r.blockedDirs, nodes, roots, range);
        return r;
    }

    /** Items per second one bridge line carries. */
    private static float bridgeCapacity(ItemBridge bridge) {
        return bridge instanceof BufferedItemBridge b ? b.displayedSpeed : 60f / Math.max(bridge.transportTime, 1f);
    }

    /** How many outlets the drills need so no bridge chain is overloaded; 1 when multiple outlets are disabled. */
    private static int outletCount(IntIntMap drillOres, Drill drill, Item item, ItemBridge bridge) {
        if (item == null || !Core.settings.getBool("autodrill-multiple-outlets", true)) return 1;
        int ores = 0;
        for (IntIntMap.Entry e : drillOres) ores += e.value;
        float rate = 60f / drill.getDrillTime(item) * ores; // items/second of the whole patch
        float capacity = bridgeCapacity(bridge)*0.95f; // 5% safety magin
        return Math.max(1, Mathf.ceil(rate / capacity));
    }

    /**
     * Finds up to [count] outlets. The drills are sorted along the output side and split into [count] groups of equal
     * ore; each group gets an outlet beyond its outermost node. A group whose outlet is blocked just routes to the others.
     */
    private static IntSeq findOutlets(IntSet nodes, Seq<BuildPlan> drillPlans, IntIntMap drillOres, Direction direction,
                                      PlacementGrid grid, int range, int count) {
        IntSeq outlets = new IntSeq();
        if (count <= 1) {
            int o = findOutlet(nodes, Integer.MIN_VALUE, Integer.MAX_VALUE, direction, grid, range, outlets);
            if (o != -1) outlets.add(o);
            return outlets;
        }

        Seq<BuildPlan> sorted = drillPlans.copy();
        sorted.sort(p -> direction.secondaryAxis(new Point2(p.x, p.y)));
        int total = 0;
        for (BuildPlan p : sorted) total += drillOres.get(Point2.pack(p.x, p.y), 1);

        int acc = 0, group = 1, lo = Integer.MIN_VALUE;
        for (int i = 0; i < sorted.size; i++) {
            BuildPlan p = sorted.get(i);
            acc += drillOres.get(Point2.pack(p.x, p.y), 1);
            int sa = direction.secondaryAxis(new Point2(p.x, p.y));
            boolean last = i == sorted.size - 1;
            int nextSa = last ? Integer.MAX_VALUE : direction.secondaryAxis(new Point2(sorted.get(i + 1).x, sorted.get(i + 1).y));
            // close a group once it holds its share, but never between drills in the same column
            if (!last && (nextSa == sa || (long)acc * count < (long)total * group)) continue;
            int hi = last ? Integer.MAX_VALUE : (sa + nextSa) / 2 + 1;
            int o = findOutlet(nodes, lo, hi, direction, grid, range, outlets);
            if (o != -1) outlets.add(o);
            lo = hi;
            group++;
        }
        return outlets;
    }

    /**
     * Outlet for the nodes whose side-axis position is in [lo, hi): ideally one grid step beyond the outermost of them
     * in the output direction. If that tile is blocked, try other distances within bridge range, then slide sideways,
     * so a single rock or building does not cancel the whole layout. Never next to one of the [taken] outlets.
     * @return the outlet position, or -1 if there is none
     */
    private static int findOutlet(IntSet nodes, int lo, int hi, Direction direction, PlacementGrid grid, int range, IntSeq taken) {
        int outerPos = -1, outerVal = Integer.MIN_VALUE;
        for (IntSet.IntSetIterator it = new IntSet.IntSetIterator(nodes); it.hasNext; ) {
            int p = it.next();
            Point2 pt = new Point2(Point2.x(p), Point2.y(p));
            int sa = direction.secondaryAxis(pt);
            if (sa < lo || sa >= hi) continue;
            int v = direction.primaryAxis(pt);
            if (v > outerVal) {
                outerVal = v;
                outerPos = p;
            }
        }
        if (outerPos == -1) return -1;
        int ox = Point2.x(outerPos), oy = Point2.y(outerPos);
        // grid spacing (3) first, then the remaining distances within bridge range
        IntSeq distances = new IntSeq();
        if (range >= 3) distances.add(3);
        for (int d = 1; d <= range; d++) if (d != 3) distances.add(d);
        for (int side = 0; side <= 2; side++) {
            for (int sign : side == 0 ? new int[]{1} : new int[]{1, -1}) {
                for (int di = 0; di < distances.size; di++) {
                    int dist = distances.get(di);
                    int cx = ox + direction.p.x * dist + direction.p.y * side * sign;
                    int cy = oy + direction.p.y * dist + direction.p.x * side * sign;
                    if (Vars.world.tile(cx, cy) == null || !grid.canPlace(Blocks.itemBridge, cx, cy, 0)) continue;
                    // a sideways outlet must still be in line with something to link from
                    if (side != 0 && !hasAlignedNode(nodes, cx, cy, range)) continue;
                    // touching outlets would dump into each other
                    if (nearTaken(taken, cx, cy)) continue;
                    return Point2.pack(cx, cy);
                }
            }
        }
        return -1;
    }

    private static boolean nearTaken(IntSeq taken, int x, int y) {
        for (int i = 0; i < taken.size; i++) {
            int t = taken.get(i);
            if (Math.abs(Point2.x(t) - x) <= 1 && Math.abs(Point2.y(t) - y) <= 1) return true;
        }
        return false;
    }

    /**
     * Re-picks every bridge's link so the items spread over parallel routes instead of piling onto the first route the
     * BFS found. Nodes are handled from the deepest up, heaviest first, so a node's own load is complete when it picks.
     * Each one links to the least-loaded node one hop closer to an outlet (or, failing that, any closer node), within the
     * same in-line/range/blocked-direction rules, so no route gets longer. Relay nodes that were unused may now carry items.
     * Fills [load] with the final per-node load and rewrites [parent].
     */
    private static void balanceLoad(IntIntMap load, IntIntMap parent, IntIntMap depth, IntMap<IntSeq> blockedDirs, IntSet nodes, IntSet roots, int range) {
        int maxDepth = 0;
        for (IntIntMap.Entry e : depth) maxDepth = Math.max(maxDepth, e.value);

        for (int d = maxDepth; d >= 1; d--) {
            // Nodes at this depth that carry something; children (all deeper) were already settled
            IntSeq level = new IntSeq();
            for (IntIntMap.Entry e : depth) {
                if (e.value == d && load.get(e.key, 0) > 0 && !roots.contains(e.key)) level.add(e.key);
            }
            // Heaviest first: big flows get the emptiest routes, small ones fill the gaps
            Seq<Integer> ordered = new Seq<>();
            for (int i = 0; i < level.size; i++) ordered.add(level.get(i));
            ordered.sort(p -> -load.get(p, 0));

            for (int node : ordered) {
                int target = leastLoadedParent(node, d, d - 1, load, depth, blockedDirs.get(node), nodes, range);
                if (target == -1) target = leastLoadedParent(node, d, -1, load, depth, blockedDirs.get(node), nodes, range);
                if (target == -1) target = parent.get(node, -1); // keep the old link: always valid
                if (target == -1) continue;
                parent.put(node, target);
                load.increment(target, load.get(node, 0));
            }
        }
    }

    /** Least-loaded node in line with [node] and in range, at depth [wantDepth] (or any lower depth if -1), whose direction isn't [blocked]. */
    private static int leastLoadedParent(int node, int nodeDepth, int wantDepth, IntIntMap load, IntIntMap depth, IntSeq blocked, IntSet nodes, int range) {
        int x = Point2.x(node), y = Point2.y(node);
        int best = -1, bestLoad = Integer.MAX_VALUE, bestDst = Integer.MAX_VALUE;
        for (Direction dir : Direction.values()) {
            if (blocked != null && blocked.contains(directionOf(dir.p.x, dir.p.y))) continue;
            for (int dist = 1; dist <= range; dist++) {
                int n = Point2.pack(x + dir.p.x * dist, y + dir.p.y * dist);
                if (!nodes.contains(n)) continue;
                int nd = depth.get(n, -1);
                if (nd < 0 || nd >= nodeDepth || (wantDepth != -1 && nd != wantDepth)) continue;
                int l = load.get(n, 0);
                // Tie-break on distance, which keeps the regular look of the original layout
                if (l < bestLoad || (l == bestLoad && dist < bestDst)) {
                    best = n;
                    bestLoad = l;
                    bestDst = dist;
                }
            }
        }
        return best;
    }

    /**
     * Picks what output node [o] should link to: its BFS parent when allowed, otherwise any reached node
     * in line and in range with a lower depth. A link may not point toward [toDrill] or any [blocked] direction.
     * @return the parent position, or -1 if there is none
     */
    private static int findParent(int o, int toDrill, IntSeq blocked, IntSet nodes, IntIntMap depth, int current, int range) {
        int ox = Point2.x(o), oy = Point2.y(o);
        int oDepth = depth.get(o, 0);
        if (current != -1) {
            int dir = directionOf(Point2.x(current) - ox, Point2.y(current) - oy);
            if (dir != toDrill && (blocked == null || !blocked.contains(dir))) return current;
            if (blocked != null && !blocked.isEmpty()) return -1; // already serving a drill, its link is settled
        }
        int best = -1, bestDepth = Integer.MAX_VALUE;
        for (Direction dir : Direction.values()) {
            int d = directionOf(dir.p.x, dir.p.y);
            if (d == toDrill || (blocked != null && blocked.contains(d))) continue;
            for (int dist = 1; dist <= range; dist++) {
                int n = Point2.pack(ox + dir.p.x * dist, oy + dir.p.y * dist);
                if (!nodes.contains(n)) continue;
                int nd = depth.get(n, -1);
                if (nd >= 0 && nd < oDepth && nd < bestDepth) {
                    best = n;
                    bestDepth = nd;
                }
            }
        }
        return best;
    }

    /** Direction (0 right, 1 up, 2 left, 3 down, like Building.relativeTo) from bridge [pos] to the adjacent drill [dp], -1 if not adjacent on a side. */
    private static int directionToward(int pos, BuildPlan dp, Drill drill) {
        int x = Point2.x(pos), y = Point2.y(pos);
        int min = -(drill.size - 1) / 2;
        int minX = dp.x + min, minY = dp.y + min, maxX = minX + drill.size - 1, maxY = minY + drill.size - 1;
        boolean inX = x >= minX && x <= maxX, inY = y >= minY && y <= maxY;
        if (inY && x == minX - 1) return 0;
        if (inX && y == minY - 1) return 1;
        if (inY && x == maxX + 1) return 2;
        if (inX && y == maxY + 1) return 3;
        return -1;
    }

    private static int directionOf(int dx, int dy) {
        if (dx > 0 && dy == 0) return 0;
        if (dy > 0 && dx == 0) return 1;
        if (dx < 0 && dy == 0) return 2;
        if (dy < 0 && dx == 0) return 3;
        return -1;
    }

    private static boolean hasAlignedNode(IntSet nodes, int x, int y, int range) {
        for (Direction dir : Direction.values()) {
            for (int dist = 1; dist <= range; dist++) {
                if (nodes.contains(Point2.pack(x + dir.p.x * dist, y + dir.p.y * dist))) return true;
            }
        }
        return false;
    }

    /**
     * Add item bridges of our team that sit in line with, and in range of, a candidate node and whose chain has room
     * left. They become extra roots: new bridges may link into them, but they are never reconfigured.
     * Fills [chainOf] (bridge -> end of its chain) and [chainBudget] (chain end -> ore tiles of [drill] mining [item]
     * the chain can still take).
     */
    private static void addExistingBridges(IntSet nodes, IntSet roots, Team team, int range, Drill drill, Item item,
                                           ItemBridge bridge, IntIntMap chainOf, IntIntMap chainBudget) {
        float perOre = item == null ? 0f : 60f / drill.getDrillTime(item); // items/second one ore tile adds
        float capacity = bridgeCapacity(bridge);
        IntSet checked = new IntSet();
        IntSeq candidates = new IntSet.IntSetIterator(nodes).toArray();
        for (int i = 0; i < candidates.size; i++) {
            int p = candidates.get(i);
            int x = Point2.x(p), y = Point2.y(p);
            for (Direction dir : Direction.values()) {
                for (int dist = 1; dist <= range; dist++) {
                    Tile t = Vars.world.tile(x + dir.p.x * dist, y + dir.p.y * dist);
                    if (t == null || !(t.build instanceof ItemBridge.ItemBridgeBuild b) || t.block() != Blocks.itemBridge
                        || b.team != team || b.tile != t || !checked.add(t.pos())) continue;
                    int end = chainEnd(b);
                    if (end == -1) continue; // loops back on itself
                    if (!chainBudget.containsKey(end)) {
                        float spare = capacity - chainFlow((ItemBridge.ItemBridgeBuild)Vars.world.build(end), capacity);
                        chainBudget.put(end, perOre <= 0f ? 0 : (int)(spare / perOre));
                    }
                    if (chainBudget.get(end, 0) <= 0) continue; // already full
                    nodes.add(t.pos());
                    roots.add(t.pos());
                    chainOf.put(t.pos(), end);
                }
            }
        }
    }

    /** The bridge at the end of [b]'s chain, following links, or -1 if the links loop. */
    private static int chainEnd(ItemBridge.ItemBridgeBuild b) {
        IntSet seen = new IntSet();
        while (seen.add(b.pos())) {
            if (!(Vars.world.build(b.link) instanceof ItemBridge.ItemBridgeBuild next) || !((ItemBridge)b.block).linkValid(b.tile, next.tile)) return b.pos();
            b = next;
        }
        return -1;
    }

    /**
     * Items per second already entering the chain ending at [end]: the bridges feeding into it, through their incoming
     * links, and what the buildings next to them push in. Drills count at their full (boosted when watered) rate.
     * Anything else that could push items in, like a conveyor facing a bridge or a factory, can't be measured,
     * so it is assumed to fill the chain.
     */
    private static float chainFlow(ItemBridge.ItemBridgeBuild end, float capacity) {
        float flow = 0f;
        IntSet seen = new IntSet();
        Queue<ItemBridge.ItemBridgeBuild> queue = new Queue<>();
        queue.addLast(end);
        seen.add(end.pos());
        while (!queue.isEmpty()) {
            ItemBridge.ItemBridgeBuild b = queue.removeFirst();
            for (int i = 0; i < b.incoming.size; i++) {
                if (Vars.world.build(b.incoming.get(i)) instanceof ItemBridge.ItemBridgeBuild in && in.link == b.pos() && seen.add(in.pos())) {
                    queue.addLast(in);
                }
            }
            for (mindustry.gen.Building other : b.proximity) {
                if (other instanceof ItemBridge.ItemBridgeBuild) continue; // a linked bridge only passes items along its link
                if (other instanceof Drill.DrillBuild d) {
                    if (d.dominantItem == null || d.dominantItems <= 0) continue;
                    Drill db = (Drill)d.block;
                    float rate = 60f / db.getDrillTime(d.dominantItem) * d.dominantItems;
                    if (d.optionalEfficiency > 0f) rate *= db.liquidBoostIntensity * db.liquidBoostIntensity;
                    flow += Math.max(rate, d.lastDrillSpeed * 60f * d.timeScale());
                } else if (other.block.outputsItems() && !(other.block.rotate && other.front() != b)) {
                    return capacity;
                }
            }
        }
        return flow;
    }

    private static boolean isDrillTile(Tile tile) {
        short x = tile.x;
        short y = tile.y;

        switch (x % 6) {
            case 0:
            case 2:
                if ((y - 1) % 6 == 0) return true;
                break;
            case 1:
                if ((y - 3) % 6 == 0 || (y - 3) % 6 == 2) return true;
                break;
            case 3:
            case 5:
                if ((y - 4) % 6 == 0) return true;
                break;
            case 4:
                if ((y) % 6 == 0 || (y) % 6 == 2) return true;
                break;
        }

        return false;
    }

    private static boolean isBridgeTile(Tile tile) {
        short x = tile.x;
        short y = tile.y;

        return x % 3 == 0 && y % 3 == 0;
    }
}