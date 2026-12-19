package client;

import arc.func.*;
import arc.math.geom.*;
import arc.struct.*;
import mindustry.entities.*;
import mindustry.entities.IncrementalQuadTree.*;
import org.junit.jupiter.api.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

/** Randomized comparison of {@link IncrementalQuadTree} against brute force, covering the ways entities move in game. */
public class IncrementalQuadTreeTests{
    static final float W = 2000, H = 2000;

    /** Mirrors HitboxComp: membership links, fence check in set(), raw field writes elsewhere. */
    static class Ent implements Member{
        float x, y, size;
        int team;
        Node n0, n1;
        int i0, i1;
        float fx0 = Float.NEGATIVE_INFINITY, fy0 = Float.NEGATIVE_INFINITY, fx1 = Float.POSITIVE_INFINITY, fy1 = Float.POSITIVE_INFINITY;

        @Override public void hitbox(Rect r){ r.setCentered(x, y, size, size); }
        @Override public Node treeNode(int s){ return s == 0 ? n0 : n1; }
        @Override public int treeIndex(int s){ return s == 0 ? i0 : i1; }
        @Override public void treeLink(int s, Node n, int i){ if(s == 0){ n0 = n; i0 = i; }else{ n1 = n; i1 = i; } }
        @Override public void treeFence(float a, float b, float c, float d){ fx0 = a; fy0 = b; fx1 = c; fy1 = d; }

        void set(float nx, float ny){
            x = nx;
            y = ny;
            float h = size / 2f;
            if(!(x - h >= fx0 && x + h <= fx1 && y - h >= fy0 && y + h <= fy1)) IncrementalQuadTree.moved(this);
        }
    }

    static Rect bounds(){
        return new Rect(-50, -50, W + 100, H + 100);
    }

    @Test
    void randomized(){
        for(long seed = 0; seed < 150; seed++){
            run(seed, 0f);
            run(seed, 0.5f);
        }
    }

    @SuppressWarnings("unchecked")
    void run(long seed, float looseness){
        Random r = new Random(seed);
        var group = new IncrementalQuadTree<Ent>(bounds(), IncrementalQuadTree.slotGroup, looseness, 8, 16f);
        IncrementalQuadTree<Ent>[] teams = new IncrementalQuadTree[3];
        for(int i = 0; i < teams.length; i++) teams[i] = new IncrementalQuadTree<>(bounds(), IncrementalQuadTree.slotTeam, looseness, 8, 16f);
        Seq<Ent> all = new Seq<>(), pool = new Seq<>();

        for(int step = 0; step < 1500; step++){
            String where = "seed " + seed + " k " + looseness + " step " + step;
            int op = r.nextInt(100);

            if(op < 15 || all.size < 5){ //add; pooled entities are reused like bullets
                Ent e = pool.isEmpty() || r.nextBoolean() ? new Ent() : pool.pop();
                e.x = r.nextInt(20) == 0 ? -300 : r.nextFloat() * W; //sometimes outside the bounds
                e.y = r.nextFloat() * H;
                e.size = r.nextInt(10) == 0 ? 60 + r.nextFloat() * 120 : 4 + r.nextFloat() * 30;
                if(r.nextInt(10) == 0) e.x = e.y = 700; //many stacked on one point
                e.team = r.nextInt(3);
                all.add(e);
                group.insert(e);
                teams[e.team].update(e);
            }else if(op < 25){ //remove after moving
                Ent e = all.remove(r.nextInt(all.size));
                e.x += 300;
                IncrementalQuadTree.removeAll(e);
                pool.add(e);
            }else if(op < 55){ //movement: half through set() (hooked), half raw writes, then the per-tick pass
                for(Ent e : all){
                    float dx = (r.nextFloat() - 0.5f) * 12, dy = (r.nextFloat() - 0.5f) * 12;
                    if(r.nextBoolean()) e.set(e.x + dx, e.y + dy);
                    else{ e.x += dx; e.y += dy; }
                }
                for(Ent e : all){
                    group.update(e);
                    teams[e.team].update(e);
                }
                assertNull(group.validate(), where);
                for(var t : teams) assertNull(t.validate(), where);
            }else if(op < 70){ //teleport / knockback through set(); must be visible immediately
                Ent e = all.get(r.nextInt(all.size));
                if(r.nextBoolean()) e.set(r.nextFloat() * W, r.nextFloat() * H);
                else e.set(e.x + (r.nextFloat() - 0.5f) * 200, e.y + (r.nextFloat() - 0.5f) * 200);
                check(group, all, -1, r, where);
                check(teams[e.team], all, e.team, r, where);
            }else if(op < 75){ //hitSize change and team change, then teleport without a per-tick pass
                Ent e = all.get(r.nextInt(all.size));
                e.size = 4 + r.nextFloat() * 150;
                e.team = r.nextInt(3);
                group.update(e);
                teams[e.team].update(e);
                e.set(r.nextFloat() * W, r.nextFloat() * H);
                check(group, all, -1, r, where);
                check(teams[e.team], all, e.team, r, where);
            }else if(op < 88){ //removals, insertions and nested queries from inside a query callback
                float qx = r.nextFloat() * W, qy = r.nextFloat() * H, qs = 50 + r.nextFloat() * 600;
                Set<Ent> expected = brute(all, -1, qx, qy, qs, qs);
                Seq<Ent> visited = new Seq<>();
                group.intersect(qx, qy, qs, qs, (Cons<Ent>)e -> {
                    visited.add(e);
                    if(r.nextInt(4) == 0 && all.remove(e, true)){
                        IncrementalQuadTree.removeAll(e);
                        pool.add(e);
                    }
                    if(r.nextInt(4) == 0){
                        Ent n = new Ent();
                        n.x = r.nextFloat() * W;
                        n.y = r.nextFloat() * H;
                        n.size = 8;
                        all.add(n);
                        group.insert(n);
                        teams[0].update(n);
                    }
                    group.intersect(e.x - 20, e.y - 20, 40, 40, (Cons<Ent>)o -> {});
                });
                Set<Ent> visitedSet = identitySet();
                for(Ent e : visited) assertTrue(visitedSet.add(e), where + ": visited twice");
                assertEquals(expected, visitedSet, where + ": callback query");
            }else{
                check(group, all, -1, r, where);
                for(int t = 0; t < teams.length; t++) check(teams[t], all, t, r, where);
            }

            int teamTotal = 0;
            for(var t : teams) teamTotal += t.size();
            assertEquals(all.size, group.size(), where);
            assertEquals(all.size, teamTotal, where);
        }
    }

    /**
     * Readers on other threads query while the owner thread churns the tree. Sentinels never move, but the churn around them
     * constantly splits and collapses their nodes, so a torn read would miss or duplicate them.
     */
    @Test
    @SuppressWarnings("unchecked")
    void concurrentQueries() throws Exception{
        Random r = new Random(7);
        //small nodes: lots of splitting and collapsing
        var tree = new IncrementalQuadTree<Ent>(bounds(), IncrementalQuadTree.slotGroup, 0f, 4, 8f);

        Seq<Ent> sentinels = new Seq<>();
        for(int i = 0; i < 300; i++){
            Ent e = new Ent();
            e.x = r.nextFloat() * W;
            e.y = r.nextFloat() * H;
            e.size = 4 + r.nextFloat() * 40;
            sentinels.add(e);
            tree.insert(e); //this thread becomes the owner
        }

        Seq<Ent> churn = new Seq<>();
        for(int i = 0; i < 3000; i++){
            Ent e = new Ent();
            e.x = r.nextFloat() * W;
            e.y = r.nextFloat() * H;
            e.size = 4 + r.nextFloat() * 20;
            churn.add(e);
            tree.insert(e);
        }

        long retriesBefore = IncrementalQuadTree.foreignRetries.get(), mutationsBefore = IncrementalQuadTree.foreignMutations.get();
        AtomicBoolean stop = new AtomicBoolean();
        ConcurrentLinkedQueue<String> failures = new ConcurrentLinkedQueue<>();
        AtomicLong queries = new AtomicLong();
        Ent[] churnArray = churn.toArray(Ent.class);

        int readers = 4;
        ExecutorService pool = Executors.newFixedThreadPool(readers);
        for(int t = 0; t < readers; t++){
            long seed = t;
            pool.submit(() -> {
                Random rr = new Random(seed);
                Rect hb = new Rect();
                while(!stop.get() && failures.size() < 20){
                    float x = rr.nextFloat() * W - 100, y = rr.nextFloat() * H - 100, w = 50 + rr.nextFloat() * 700, h = 50 + rr.nextFloat() * 700;
                    int mode = rr.nextInt(4);
                    Seq<Ent> found = new Seq<>();
                    switch(mode){
                        case 0 -> tree.intersect(x, y, w, h, (Cons<Ent>)found::add);
                        case 1 -> tree.intersect(x, y, w, h, found);
                        case 2 -> tree.intersect(x, y, w, h, (Boolf<Ent>)e -> { found.add(e); return false; });
                        default -> tree.getObjects(found);
                    }
                    queries.incrementAndGet();

                    Set<Ent> seen = identitySet();
                    for(Ent e : found){
                        if(!seen.add(e)) failures.add("duplicate result, mode " + mode);
                    }
                    for(Ent s : sentinels){
                        s.hitbox(hb);
                        boolean expected = mode == 3 || hb.overlaps(x, y, w, h);
                        if(expected != seen.contains(s)) failures.add("sentinel " + (expected ? "missing" : "unexpected") + ", mode " + mode);
                    }
                    if(mode == 3 && found.size < sentinels.size) failures.add("getObjects too small");

                    //a reader moving an entity: the tree must ignore it rather than be mutated from this thread
                    if(rr.nextInt(50) == 0) churnArray[rr.nextInt(churnArray.length)].set(rr.nextFloat() * W, rr.nextFloat() * H);
                }
                return null;
            });
        }

        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        int ticks = 0;
        while(System.nanoTime() < end && failures.isEmpty()){
            //owner: move everything (raw writes and set()), churn membership, then the per-tick pass
            for(Ent e : churn){
                if(r.nextInt(100) == 0) e.set(r.nextFloat() * W, r.nextFloat() * H);
                else{
                    e.x += (r.nextFloat() - 0.5f) * 30;
                    e.y += (r.nextFloat() - 0.5f) * 30;
                }
            }
            for(int i = 0; i < 100; i++){
                Ent e = churn.get(r.nextInt(churn.size));
                if(tree.contains(e)) tree.remove(e);
                else tree.insert(e);
            }
            for(Ent e : churn){
                if(tree.contains(e)) tree.update(e);
            }
            ticks++;
        }
        stop.set(true);
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "readers did not finish");

        assertTrue(failures.isEmpty(), "inconsistent off-thread reads: " + new ArrayList<>(failures));
        //otherwise the test proved nothing
        assertTrue(queries.get() > 1000, "too few queries: " + queries.get());
        assertTrue(IncrementalQuadTree.foreignRetries.get() > retriesBefore, "no read ever raced a write");
        assertTrue(IncrementalQuadTree.foreignMutations.get() > mutationsBefore, "off-thread set() should have been dropped");

        //off-thread moves were dropped; the owner's pass catches them up
        for(Ent e : churn) if(tree.contains(e)) tree.update(e);
        for(Ent e : sentinels) tree.update(e);
        assertNull(tree.validate());
        System.out.println("concurrentQueries: " + ticks + " owner ticks, " + queries.get() + " reads, " + (IncrementalQuadTree.foreignRetries.get() - retriesBefore) + " retries");
    }

    static Set<Ent> identitySet(){
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    static Set<Ent> brute(Seq<Ent> all, int team, float x, float y, float w, float h){
        Set<Ent> out = identitySet();
        Rect hb = new Rect();
        for(Ent e : all){
            if(team != -1 && e.team != team) continue;
            e.hitbox(hb);
            if(hb.overlaps(x, y, w, h)) out.add(e);
        }
        return out;
    }

    static void check(IncrementalQuadTree<Ent> tree, Seq<Ent> all, int team, Random r, String where){
        for(int q = 0; q < 8; q++){
            float x = -300 + r.nextFloat() * (W + 300), y = -300 + r.nextFloat() * (H + 300), w = r.nextFloat() * 800, h = r.nextFloat() * 800;
            Set<Ent> expected = brute(all, team, x, y, w, h);

            Set<Ent> got = identitySet();
            tree.intersect(x, y, w, h, (Cons<Ent>)got::add);
            assertEquals(expected, got, where + ": intersect(Cons)");

            Seq<Ent> out = new Seq<>();
            tree.intersect(new Rect(x, y, w, h), out);
            Set<Ent> got2 = identitySet();
            for(Ent e : out) got2.add(e);
            assertEquals(expected, got2, where + ": intersect(Seq)");

            assertEquals(!expected.isEmpty(), tree.any(x, y, w, h), where + ": any()");
            assertEquals(!expected.isEmpty(), tree.find(x, y, w, h, e -> true) != null, where + ": find()");
        }
    }
}
