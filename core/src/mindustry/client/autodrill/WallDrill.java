package mindustry.client.autodrill;

import arc.Core;
import arc.math.geom.Point2;
import arc.struct.IntSet;
import arc.struct.Queue;
import arc.struct.Seq;
import arc.util.Log;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.production.BeamDrill;


public class WallDrill {
    public static void fill(Tile tile, BeamDrill drill, Direction direction) {
        Team team = Vars.player.team();
        Seq<Tile> tiles = getConnectedWallTiles(tile, direction);

        Seq<Tile> boreTiles = new Seq<>();
        Seq<Integer> occupiedSecondaryAxis = new Seq<>();

        Direction directionOpposite = Direction.getOpposite(direction);
        // Use separate offset functions to avoid circular dependency between opposite directions
        Point2 offset = getDirectionOffsetForDrill(direction, drill);
        Point2 offsetOpposite = getDirectionOffsetForDuct(directionOpposite, drill);

        // --- Dry-run plan list ---
        Seq<BuildPlan> allPlans = new Seq<>();
        PlacementGrid grid = new PlacementGrid(team);

        // --- Phase 1: find valid bore placements ---
        for (Tile tile1 : tiles) {
            for (int i = 0; i < drill.range; i++) {
                Tile boreTile = tile1.nearby(
                    (i + 1) * -direction.p.x + offset.x,
                    (i + 1) * -direction.p.y + offset.y);
                if (boreTile == null) continue;

                BuildPlan borePlan = new BuildPlan(boreTile.x, boreTile.y, direction.r, drill);
                if (!grid.canPlace(borePlan)) continue;

                int sa = direction.secondaryAxis(new Point2(boreTile.x, boreTile.y));

                boolean occupied = false;
                for (int j = -(drill.size - 1) / 2; j <= drill.size / 2; j++) {
                    if (occupiedSecondaryAxis.contains(sa + j)) {
                        occupied = true;
                        break;
                    }
                }
                if (occupied) continue;

                for (int j = -(drill.size - 1) / 2; j <= drill.size / 2; j++) {
                    occupiedSecondaryAxis.add(sa + j);
                }

                boreTiles.add(boreTile);
                grid.tryAdd(borePlan, allPlans);
                break;
            }
        }
        if (boreTiles.isEmpty()) return;

        // Beam lanes: tiles between each bore and the wall it mines. Routes avoid
        // them so transport never sits in front of a bore.
        IntSet beamLanes = new IntSet();
        for (Tile boreTile : boreTiles) {
            for (int j = -(drill.size - 1) / 2; j <= drill.size / 2; j++) {
                for (int i = 1; i <= drill.range + drill.size / 2 + 1; i++) {
                    int lx = boreTile.x + direction.p.x * i + Math.abs(direction.p.y) * j;
                    int ly = boreTile.y + direction.p.y * i + Math.abs(direction.p.x) * j;
                    Tile lane = Vars.world.tile(lx, ly);
                    if (lane == null || lane.wallDrop() != null || lane.solid()) break;
                    beamLanes.add(Point2.pack(lx, ly));
                }
            }
        }

        // --- Phase 2: compute duct tile positions (bore output side) ---
        Seq<Tile> ductTiles = new Seq<>();
        for (Tile boreTile : boreTiles) {
            for (int i = -(drill.size - 1) / 2; i <= drill.size / 2; i++) {
                Tile ductTile = boreTile.nearby(new Point2(
                    -offsetOpposite.x + directionOpposite.p.x + (i * Math.abs(direction.p.y)),
                    -offsetOpposite.y + directionOpposite.p.y + (i * Math.abs(direction.p.x))));
                if (ductTile == null) continue;

                ductTiles.add(ductTile);
            }
        }
        if (ductTiles.isEmpty()) return;

        // --- Phase 3: pick an outlet that is actually placeable ---
        // Preferred outlet is the outermost duct tile that does not sit directly behind
        // a bore centre (as in the original mod). If that spot is blocked, fall back to
        // the next best candidate rather than giving up.
        Seq<Tile> outletCandidates = ductTiles
            .select(t -> boreTiles.find(bt ->
                direction.secondaryAxis(new Point2(bt.x, bt.y))
                    == direction.secondaryAxis(new Point2(t.x, t.y))) == null);
        if (outletCandidates.isEmpty()) outletCandidates = ductTiles.copy();
        outletCandidates.sort(t -> direction.primaryAxis(new Point2(t.x, t.y)));

        Tile outlet = null;
        boolean outletExtends = false;
        for (Tile c : outletCandidates) {
            if (!grid.canPlace(Blocks.duct, c.x, c.y, directionOpposite.r)) continue;
            boolean ext = grid.canPlace(Blocks.duct, c.x + directionOpposite.p.x, c.y + directionOpposite.p.y, directionOpposite.r);
            if (outlet == null || (ext && !outletExtends)) {
                outlet = c;
                outletExtends = ext;
            }
            if (outletExtends) break;
        }
        if (outlet == null) {
            if (Util.DEBUG) Log.info("[AutoDrill] WallDrill: no placeable outlet, committing bores only");
            Util.commitPlans(allPlans);
            return;
        }

        IntSet network = new IntSet();
        grid.tryAdd(new BuildPlan(outlet.x, outlet.y, directionOpposite.r, Blocks.duct), allPlans);
        network.add(outlet.pos());
        if (outletExtends) {
            grid.tryAdd(new BuildPlan(outlet.x + directionOpposite.p.x, outlet.y + directionOpposite.p.y,
                directionOpposite.r, Blocks.duct), allPlans);
        }

        // --- Phase 4: route every bore output into the network ---
        // Each output tile is routed (A*-style search over the live occupancy grid) to
        // the nearest tile already in the network. Terrain, buildings, bores, beam lanes
        // and previously routed ducts are all respected, and each duct is rotated toward
        // the next tile on its route, so the result is a tree draining into the outlet.
        final Tile root = outlet;
        ductTiles.sort(t -> t.dst2(root));
        PathPlanner.TileCost cost = (x, y) -> {
            if (!grid.canPlace(Blocks.duct, x, y, 0)) return -1;
            return beamLanes.contains(Point2.pack(x, y)) ? 60 : 0;
        };

        int unreachable = 0;
        for (Tile ductTile : ductTiles) {
            if (network.contains(ductTile.pos())) continue;

            Seq<Point2> path = PathPlanner.route(ductTile.x, ductTile.y, network, cost, PathPlanner.DEFAULT_BUDGET);
            if (path == null) {
                unreachable++;
                continue;
            }

            for (int i = 0; i < path.size - 1; i++) {
                Point2 p = path.get(i);
                if (network.contains(Point2.pack(p.x, p.y))) break;
                BuildPlan ductPlan = new BuildPlan(p.x, p.y, PathPlanner.rotationTowards(p, path.get(i + 1)), Blocks.duct);
                if (!grid.tryAdd(ductPlan, allPlans)) break; // cannot happen after a successful route, but never overlap
                network.add(Point2.pack(p.x, p.y));
            }
        }
        if (Util.DEBUG && unreachable > 0) {
            Log.info("[AutoDrill] WallDrill: " + unreachable + " output tiles had no obstacle-free route");
        }

        // --- Phase 5: beam nodes ---
        // Nodes are aligned with their bore along the beam axis. If the ideal tile is
        // blocked, step along that axis so the node stays aligned with the bore.
        Point2[] axisNudges = {
            new Point2(directionOpposite.p.x, directionOpposite.p.y),
            new Point2(direction.p.x, direction.p.y),
            new Point2(directionOpposite.p.x * 2, directionOpposite.p.y * 2),
            new Point2(direction.p.x * 2, direction.p.y * 2)
        };
        Tile outerMost = boreTiles.max(t -> -direction.primaryAxis(new Point2(t.x, t.y)));

        for (Tile boreTile : boreTiles) {
            Tile beamNodeTile = Vars.world.tile(
                Math.abs(direction.p.x) * outerMost.x
                    + Math.abs(direction.p.y) * boreTile.x
                    - offsetOpposite.x + directionOpposite.p.x * 2,
                Math.abs(direction.p.y) * outerMost.y
                    + Math.abs(direction.p.x) * boreTile.y
                    - offsetOpposite.y + directionOpposite.p.y * 2);
            if (beamNodeTile == null) continue;

            BuildPlan placed = grid.placeNear(Blocks.beamNode, beamNodeTile.x, beamNodeTile.y, 0, axisNudges, allPlans);
            if (placed != null) beamNodeTile = Vars.world.tile(placed.x, placed.y);

            // Chain beam nodes toward the bore if distance is large
            int guard = 0;
            while (beamNodeTile != null && beamNodeTile.dst(boreTile) > 10 * Vars.tilesize && guard++ < 32) {
                beamNodeTile = beamNodeTile.nearby(direction.p.x * 5, direction.p.y * 5);
                if (beamNodeTile == null) break;

                BuildPlan chained = grid.placeNear(Blocks.beamNode, beamNodeTile.x, beamNodeTile.y, 0, axisNudges, allPlans);
                if (chained != null) beamNodeTile = Vars.world.tile(chained.x, chained.y);
            }
        }

        // Note: bore plans were already added in Phase 1, so we don't re-add them.

        // --- Commit phase ---
        Util.commitPlans(allPlans);

        if (Util.DEBUG) {
            Log.info("[AutoDrill] WallDrill: committed " + allPlans.size + " plans for " + drill.name);
        }
    }

    private static Seq<Tile> getConnectedWallTiles(Tile tile, Direction direction) {
        Queue<Tile> queue = new Queue<>();
        Seq<Tile> tiles = new Seq<>();
        Seq<Tile> visited = new Seq<>();

        queue.addLast(tile);

        Item sourceItem = tile.wallDrop();

        // Use mechanical drill settings as base, with 0.25x multiplier for wall tiles
        // Default to 200 if setting not found
        int baseSetting = Core.settings.getInt("autodrill-mechanical-max-tiles", 200);
        int maxTiles = (int) (baseSetting * 0.25f);

        while (!queue.isEmpty() && tiles.size < maxTiles) {
            Tile currentTile = queue.removeFirst();

            if (visited.contains(currentTile)) continue;

            if (currentTile.wallDrop() == sourceItem) {
                for (int x = -2; x <= 2; x++) {
                    for (int y = -2; y <= 2; y++) {
                        if (!(x == 0 && y == 0)) {
                            Tile neighbor = currentTile.nearby(x, y);
                            if (neighbor == null) continue;

                            Tile nearby = neighbor.nearby(new Point2(-direction.p.x, -direction.p.y));
                            if (!visited.contains(neighbor) && nearby != null && !nearby.solid()) {
                                queue.addLast(neighbor);
                            }
                        }
                    }
                }
                tiles.add(currentTile);
            }
            visited.add(currentTile);
        }

        Seq<Tile> tilesCopy = tiles.copy();
        tiles.retainAll(t1 -> {
            Point2 pT1 = Util.tileToPoint2(t1);
            int paT1 = direction.primaryAxis(pT1);
            int saT1 = direction.secondaryAxis(pT1);

            return !tilesCopy.contains(t2 -> {
                Point2 pT2 = Util.tileToPoint2(t2);

                return t2 != t1 && direction.secondaryAxis(pT2) == saT1 && direction.primaryAxis(pT2) < paT1;
            });
        });

        tiles.sort(t -> direction.secondaryAxis(Util.tileToPoint2(t)));

        return tiles;
    }

    // Calculate offset for drill placement
    // Separate from duct offset to avoid circular dependency between opposite directions
    private static Point2 getDirectionOffsetForDrill(Direction direction, Block block) {
        int offset1 = (block.size - 1) / 2;
        int offset2 = block.size / 2;

        switch (direction) {
            case RIGHT -> {
                return new Point2(-offset2, 0);
            }
            case UP -> {
                return new Point2(0, -offset2);
            }
            case LEFT -> {
                return new Point2(-offset2, -1);
            }
            default -> { // DOWN
                return new Point2(-offset2, 0);
            }
        }
    }

    // Calculate offset for duct placement
    // Independent from drill offset to prevent placement conflicts
    private static Point2 getDirectionOffsetForDuct(Direction direction, Block block) {
        int offset1 = (block.size - 1) / 2;
        int offset2 = block.size / 2;

        switch (direction) {
            case RIGHT -> {
                return new Point2(-offset2, 0);
            }
            case UP -> {
                return new Point2(0, -offset2);
            }
            case LEFT -> {
                return new Point2(offset1, 0);
            }
            default -> { // DOWN
                return new Point2(offset1, 0);
            }
        }
    }
}
