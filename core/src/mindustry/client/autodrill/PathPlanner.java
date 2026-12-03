package mindustry.client.autodrill;

import arc.math.geom.Point2;
import arc.struct.IntIntMap;
import arc.struct.IntSet;
import arc.struct.Seq;
import arc.util.Nullable;
import mindustry.Vars;

import java.util.PriorityQueue;

/**
 * Grid router for AutoDrill transport lines (ducts, conveyors).
 *
 * Runs a bounded uniform-cost search (Dijkstra) from one start tile to the
 * nearest tile of a goal set, typically the transport network built so far.
 * Obstacles and soft penalties come from a {@link TileCost} callback backed by
 * a {@link PlacementGrid}, so routes go around terrain, existing buildings and
 * anything planned earlier in the same run.
 *
 * Every search has an expansion budget. When a start is enclosed or the goal is
 * out of reach, the search returns null quickly and does not scan the whole map.
 */
final class PathPlanner {
    /** Base cost of one step. Penalties from {@link TileCost} are added on top. */
    static final int STEP = 10;
    /** Extra cost for changing direction, which keeps lines straight and tidy. */
    static final int TURN = 4;
    static final int DEFAULT_BUDGET = 6000;

    private static final int[] DX = {1, 0, -1, 0};
    private static final int[] DY = {0, 1, 0, -1};

    interface TileCost {
        /** Extra cost of entering (x, y), or a negative value if the tile is impassable. */
        int cost(int x, int y);
    }

    private PathPlanner() {}

    /**
     * @return the tiles from {@code start} to the first reached goal, both included,
     *         or null if no route exists within the budget.
     */
    static @Nullable Seq<Point2> route(int sx, int sy, IntSet goals, TileCost cost, int budget) {
        int start = Point2.pack(sx, sy);
        if (goals.contains(start)) return Seq.with(new Point2(sx, sy));
        if (goals.isEmpty() || cost.cost(sx, sy) < 0) return null;

        IntIntMap g = new IntIntMap();
        IntIntMap parent = new IntIntMap();
        IntIntMap dirIn = new IntIntMap();
        IntSet closed = new IntSet();
        // (g << 32) | pos, ordered by g; stale entries are skipped lazily
        PriorityQueue<Long> open = new PriorityQueue<>();

        g.put(start, 0);
        dirIn.put(start, -1);
        open.add(((long)0 << 32) | (start & 0xffffffffL));

        int expanded = 0;
        while (!open.isEmpty()) {
            long top = open.poll();
            int pos = (int)top;
            int curG = (int)(top >>> 32);
            if (closed.contains(pos) || curG != g.get(pos, Integer.MAX_VALUE)) continue;
            closed.add(pos);

            if (goals.contains(pos)) return rebuild(pos, start, parent);
            if (++expanded > budget) {
                if (Util.DEBUG) arc.util.Log.info("[AutoDrill] route from " + sx + "," + sy + " exceeded budget");
                return null;
            }

            int x = Point2.x(pos), y = Point2.y(pos);
            int inDir = dirIn.get(pos, -1);
            for (int d = 0; d < 4; d++) {
                int nx = x + DX[d], ny = y + DY[d];
                if (Vars.world.tile(nx, ny) == null) continue;
                int npos = Point2.pack(nx, ny);
                if (closed.contains(npos)) continue;

                int step;
                if (goals.contains(npos)) {
                    step = STEP; // joining the network is always allowed
                } else {
                    int extra = cost.cost(nx, ny);
                    if (extra < 0) continue;
                    step = STEP + extra;
                }
                if (inDir != -1 && inDir != d) step += TURN;

                int ng = curG + step;
                if (ng < g.get(npos, Integer.MAX_VALUE)) {
                    g.put(npos, ng);
                    parent.put(npos, pos);
                    dirIn.put(npos, d);
                    open.add(((long)ng << 32) | (npos & 0xffffffffL));
                }
            }
        }
        return null;
    }

    private static Seq<Point2> rebuild(int goal, int start, IntIntMap parent) {
        Seq<Point2> path = new Seq<>();
        int cur = goal;
        path.add(new Point2(Point2.x(cur), Point2.y(cur)));
        while (cur != start) {
            cur = parent.get(cur, start);
            path.add(new Point2(Point2.x(cur), Point2.y(cur)));
        }
        path.reverse();
        return path;
    }

    /** Rotation (0 right, 1 up, 2 left, 3 down) of a block at {@code from} facing the adjacent tile {@code to}. */
    static int rotationTowards(Point2 from, Point2 to) {
        int dx = to.x - from.x, dy = to.y - from.y;
        if (dx > 0) return 0;
        if (dy > 0) return 1;
        if (dx < 0) return 2;
        return 3;
    }
}
