package mindustry.entities;

import arc.func.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;

import java.lang.invoke.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.*;

/**
 * Client related: an incrementally maintained quadtree for gameplay entities (units, bullets), replacing the per-tick
 * {@link QuadTree#fill(Seq)} rebuild.
 * <p>
 * Each object records which node (and index in that node) it is stored in, per tree {@link #slot}, so removal never depends on
 * its current position. An object only moves when its hitbox leaves its node's bounds, or fits into a child (lazy containment).
 * Nodes can optionally be "loose" ({@link #looseness}): bounds expanded on each side so objects move less often. Benchmarks
 * showed that loose bounds slow queries by far more than they save on maintenance, so the default is a tight tree (0).
 * <p>
 * Positions are never trusted between checks: objects are revalidated against their real hitbox by {@link #update(Member)},
 * every leaf test in a query uses the live hitbox, and members additionally get a cheap "fence" (the intersection of the
 * bounds of all nodes they are in), which {@link Member} implementations test their hitbox against whenever they move.
 * <p>
 * Structural changes requested while a query on the same thread is running (e.g. a unit killed in a query callback) are
 * deferred until the outermost query finishes, so callbacks can never corrupt the iteration.
 * <p>
 * Threading: a tree is mutated by exactly one thread, its owner (the first thread to mutate it; the logic thread in game).
 * Mutations attempted from any other thread are dropped (and counted in {@link #foreignMutations}); that is safe, because the
 * owner's per-tick maintenance inserts every missing member and its size check removes stale ones.
 * Queries from other threads (e.g. the client's pathfinding thread) are consistent: they read the structure optimistically
 * under a sequence lock, retry if the owner changed it meanwhile, and only then hand results to the caller. The result
 * holds exactly the members of one version of the tree whose hitbox overlapped the query; positions themselves are read
 * live, as entities move without locking.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class IncrementalQuadTree<T extends IncrementalQuadTree.Member> extends QuadTree<T>{
    /** Membership slot used by {@link EntityGroup} trees. */
    public static final int slotGroup = 0;
    /** Membership slot used by per-team unit trees. */
    public static final int slotTeam = 1;
    /** Number of membership slots a {@link Member} must provide. */
    public static final int slots = 2;

    private static final int opUpdate = 0, opRemove = 1, opRefresh = 2;
    private static final float inf = Float.POSITIVE_INFINITY;

    /** Which membership slot of a {@link Member} this tree uses. An object can be in at most one tree per slot. */
    public final int slot;
    /** Loose margin on each side of a node, as a fraction of the node's size. 0 (the default) is a regular, tight quadtree. */
    public final float looseness;
    /** A leaf splits when it would hold more than this many objects. */
    public final int splitSize;
    /** A subtree collapses into its root when it holds at most this many objects. */
    public final int mergeSize;
    /** Nodes this small never split. */
    public final float minNodeSize;

    /** Number of times maintenance had to fall back to a full rebuild because a tree held a stale entry. Should stay 0. */
    public static int fallbackRebuilds;

    /** Off-thread queries, retries of off-thread queries (due to a concurrent mutation) and dropped off-thread mutations. */
    public static final AtomicLong foreignReads = new AtomicLong(), foreignRetries = new AtomicLong(), foreignMutations = new AtomicLong();
    /**
     * Debugging aid: hand every query's results over in random order, to check that no gameplay code depends on the order
     * (which differs from Arc's {@link QuadTree}). Enabled with {@code -Dmindustry.shuffleQueries=true}.
     */
    public static boolean shuffleResults = Boolean.getBoolean("mindustry.shuffleQueries");
    /** Separate from the game's RNG, so shuffling doesn't change its random sequence. */
    private static final java.util.Random shuffleRandom = new java.util.Random();

    /** Debugging aid: log each call site of an off-thread query or mutation. Walks the stack every time, so it is off by default. Enabled with {@code -Dmindustry.logForeignQueries=true}. */
    public static boolean logForeignAccess = Boolean.getBoolean("mindustry.logForeignQueries");

    /** Call sites already logged by {@link #logForeign}. */
    private static final ObjectSet<String> loggedCallers = new ObjectSet<>();

    private static final VarHandle seqHandle;

    static{
        try{
            seqHandle = MethodHandles.lookup().findVarHandle(IncrementalQuadTree.class, "seq", int.class);
        }catch(ReflectiveOperationException e){
            throw new RuntimeException(e);
        }
    }

    protected final Node root;
    protected int members, iterating;
    /** The only thread allowed to mutate this tree; set by the first mutation. Every other thread is a reader. */
    protected volatile @Nullable Thread thread;
    /** Sequence lock for off-thread readers: odd while the owner is changing the structure. Only accessed through {@link #seqHandle}. */
    private int seq;
    private int writeDepth;

    /** Scratch rects: {@link #hb} for mutations, {@link #qr} for queries, {@link #sr} for split/collapse. */
    protected final Rect hb = new Rect(), qr = new Rect(), sr = new Rect();
    protected final Seq<T> pending = new Seq<>(false);
    protected final IntSeq pendingOps = new IntSeq();

    public IncrementalQuadTree(Rect bounds, int slot){
        this(bounds, slot, 0f, 16, 16f);
    }

    public IncrementalQuadTree(Rect bounds, int slot, float looseness, int splitSize, float minNodeSize){
        super(bounds);
        if(slot < 0 || slot >= slots) throw new IllegalArgumentException("Invalid slot: " + slot);
        this.slot = slot;
        this.looseness = looseness;
        this.splitSize = splitSize;
        this.mergeSize = Math.max(splitSize / 2, 1);
        this.minNodeSize = minNodeSize;
        root = new Node(this, null, bounds.x, bounds.y, bounds.width, bounds.height);
        //the root accepts everything, including objects outside the bounds (same as QuadTree#fill)
        root.lx0 = root.ly0 = -inf;
        root.lx1 = root.ly1 = inf;
    }

    /** @return the number of objects in this tree. */
    public int size(){
        return members;
    }

    /** @return whether this object is currently stored in this tree. */
    public boolean contains(T obj){
        return member(obj) != null;
    }

    //region mutation

    /** Inserts the object, or revalidates its position if it is already a member. */
    @Override
    public void insert(T obj){
        update(obj);
    }

    /**
     * Makes sure the object is in this tree at a position consistent with its current hitbox.
     * Inserts it if it isn't a member (taking it out of any other tree using the same slot); otherwise only moves it
     * if its hitbox left its node's loose bounds, or if it now fits a deeper node.
     */
    public void update(T obj){
        if(!writable() || defer(obj, opUpdate)) return;

        Node n = obj.treeNode(slot);
        if(n != null){
            if(n.owner == this){
                if(n.has(obj, obj.treeIndex(slot))){
                    obj.hitbox(hb);
                    revalidate(n, obj, hb);
                    return;
                }
            }else{
                //e.g. a unit that changed teams
                ((IncrementalQuadTree)n.owner).remove(obj);
            }
        }

        obj.hitbox(hb);
        beginWrite();
        try{
            place(root, obj, hb);
            members++;
            totalObjects = members;
        }finally{
            endWrite();
        }
        updateFence(obj);
    }

    /** Like {@link #update(Member)}, but never inserts: does nothing if the object is not a member. */
    public void refresh(T obj){
        if(!writable() || defer(obj, opRefresh)) return;
        Node n = member(obj);
        if(n != null){
            obj.hitbox(hb);
            revalidate(n, obj, hb);
        }
    }

    @Override
    public boolean remove(T obj){
        if(!writable()) return false;
        if(defer(obj, opRemove)) return member(obj) != null;

        Node n = member(obj);
        if(n == null) return false;

        beginWrite();
        try{
            unlink(n, obj);
            members--;
            totalObjects = members;
            merge(n);
        }finally{
            endWrite();
        }
        updateFence(obj);
        return true;
    }

    /** Rebuilds this tree from scratch. Only for recovery; normal maintenance is incremental. */
    @Override
    public void fill(Seq<T> list){
        clear();
        Object[] items = list.items;
        for(int i = 0; i < list.size; i++){
            update((T)items[i]);
        }
    }

    /**
     * Removes all objects. Their membership links are left dangling; that is safe, as links are always validated against the
     * node contents before use.
     */
    @Override
    public void clear(){
        if(!writable()) return;
        if(iterating > 0){
            //defer: clearing under a running query would break its iteration
            pending.add((T)null);
            pendingOps.add(-1);
            return;
        }
        beginWrite();
        try{
            clearNode(root);
            members = 0;
            totalObjects = 0;
        }finally{
            endWrite();
        }
    }

    /**
     * @return whether the calling thread may mutate this tree. The first mutating thread becomes the owner; mutations from
     * other threads are dropped and counted.
     */
    protected boolean writable(){
        Thread current = Thread.currentThread(), owner = thread;
        if(owner == current) return true;
        if(owner == null){
            thread = current;
            return true;
        }
        foreignMutations.incrementAndGet();
        logForeign("mutation");
        return false;
    }

    /** Marks the start of a structural change, for off-thread readers. Must be paired with {@link #endWrite()} in a finally. */
    protected void beginWrite(){
        if(writeDepth++ == 0){
            seqHandle.setOpaque(this, seq + 1);
            //the odd sequence must be visible before any structural write
            VarHandle.storeStoreFence();
        }
    }

    protected void endWrite(){
        if(--writeDepth == 0){
            //release: all structural writes are visible before the even sequence
            seqHandle.setRelease(this, seq + 1);
        }
    }

    /** @return whether the operation was deferred because a query is running on this (the owner) thread. */
    protected boolean defer(T obj, int op){
        if(iterating > 0){
            pending.add(obj);
            pendingOps.add(op);
            return true;
        }
        return false;
    }

    protected void flush(){
        //ops may be appended while flushing; never, as iterating is 0, but loop by index regardless
        for(int i = 0; i < pending.size; i++){
            T obj = (T)((Object[])pending.items)[i];
            switch(pendingOps.items[i]){
                case opUpdate -> update(obj);
                case opRefresh -> refresh(obj);
                case opRemove -> remove(obj);
                default -> clear();
            }
        }
        pending.clear();
        pendingOps.clear();
    }

    /** @return the node holding this object in this tree, or null if it is not a member. */
    protected @Nullable Node member(T obj){
        Node n = obj.treeNode(slot);
        return n != null && n.owner == this && n.has(obj, obj.treeIndex(slot)) ? n : null;
    }

    /** Moves the object if it left its node's loose bounds, or if it fits into a child of its node. */
    protected void revalidate(Node n, T obj, Rect box){
        Node from;
        if(n.parent != null && !n.contains(box)){
            //left the loose bounds: go up to the first ancestor that contains it, then back down
            from = n.parent;
            while(from.parent != null && !from.contains(box)) from = from.parent;
        }else if(!n.leaf && n.child(box).contains(box)){
            //still fine here, but it fits deeper now; keeps objects from piling up in high nodes
            from = n;
        }else{
            return;
        }

        beginWrite();
        try{
            unlink(n, obj);
            place(from, obj, box);
            merge(n);
        }finally{
            endWrite();
        }
        updateFence(obj);
    }

    /** Stores the object in the deepest node below (and including) start that contains its box. */
    protected void place(Node n, T obj, Rect box){
        float cx = box.x + box.width / 2f, cy = box.y + box.height / 2f;
        while(true){
            if(n.leaf){
                if(n.size < splitSize || n.width <= minNodeSize || n.height <= minNodeSize) break;
                split(n);
            }
            Node c = n.child(cx, cy);
            if(!c.contains(box)) break;
            n = c;
        }

        n.add(obj, slot);
        for(Node p = n; p != null; p = p.parent) p.count++;
    }

    /** Takes the object out of its node, fixing the subtree counts. Does not touch {@link #members}. */
    protected void unlink(Node n, T obj){
        n.removeAt(obj.treeIndex(slot), slot);
        obj.treeLink(slot, null, 0);
        for(Node p = n; p != null; p = p.parent) p.count--;
    }

    protected void split(Node n){
        if(n.bl == null){
            float w = n.width / 2f, h = n.height / 2f;
            n.bl = new Node(this, n, n.x, n.y, w, h);
            n.br = new Node(this, n, n.x + w, n.y, w, h);
            n.tl = new Node(this, n, n.x, n.y + h, w, h);
            n.tr = new Node(this, n, n.x + w, n.y + h, w, h);
        }
        n.leaf = false;

        //push down everything that fits into a child
        Object[] items = n.items;
        for(int i = 0; i < n.size; i++){
            T obj = (T)items[i];
            obj.hitbox(sr);
            Node c = n.child(sr);
            if(c.contains(sr)){
                n.removeAt(i, slot);
                c.add(obj, slot);
                c.count++;
                updateFence(obj);
                i--;
            }
        }
    }

    /** Collapses the highest ancestor (from n upwards) whose subtree has become small enough. */
    protected void merge(Node n){
        Node target = null;
        for(Node p = n; p != null; p = p.parent){
            if(!p.leaf && p.count <= mergeSize) target = p;
        }
        if(target != null){
            collapse(target, target);
            target.leaf = true;
        }
    }

    protected void collapse(Node into, Node n){
        if(!n.leaf){
            n.leaf = true;
            if(n.bl.count > 0) pull(into, n.bl);
            if(n.br.count > 0) pull(into, n.br);
            if(n.tl.count > 0) pull(into, n.tl);
            if(n.tr.count > 0) pull(into, n.tr);
        }
    }

    protected void pull(Node into, Node n){
        for(int i = 0; i < n.size; i++){
            T obj = (T)n.items[i];
            n.items[i] = null;
            into.add(obj, slot);
            obj.hitbox(sr);
            updateFence(obj);
        }
        n.size = 0;
        n.count = 0;
        collapse(into, n);
    }

    protected void clearNode(Node n){
        if(n.size > 0) java.util.Arrays.fill(n.items, 0, n.size, null);
        n.size = 0;
        n.count = 0;
        if(!n.leaf){
            clearNode(n.bl);
            clearNode(n.br);
            clearNode(n.tl);
            clearNode(n.tr);
            n.leaf = true;
        }
    }

    //endregion
    //region static member helpers

    /** @return whether the calling thread may change this object's links: it must own every tree the object is in. */
    protected static boolean ownsLinks(Member m){
        Thread current = Thread.currentThread();
        for(int s = 0; s < slots; s++){
            Node n = m.treeNode(s);
            if(n != null && n.owner.thread != current && n.owner.thread != null){
                foreignMutations.incrementAndGet();
                logForeign("mutation");
                return false;
            }
        }
        return true;
    }

    /** Removes the object from every tree it is in. */
    public static void removeAll(Member m){
        if(!ownsLinks(m)) return;
        for(int s = 0; s < slots; s++){
            Node n = m.treeNode(s);
            if(n != null) ((IncrementalQuadTree)n.owner).remove(m);
        }
        //links may have been stale; make sure no fence is left behind
        for(int s = 0; s < slots; s++){
            if(m.treeNode(s) != null && !m.treeNode(s).has(m, m.treeIndex(s))) m.treeLink(s, null, 0);
        }
        updateFence(m);
    }

    /**
     * Called by a {@link Member} when its hitbox left its fence: revalidates it in every tree it is in.
     * Never inserts the object anywhere. Ignored off the owner thread; the owner's next check picks the move up.
     */
    public static void moved(Member m){
        if(!ownsLinks(m)) return;
        boolean stale = false;
        for(int s = 0; s < slots; s++){
            Node n = m.treeNode(s);
            if(n == null) continue;
            if(n.has(m, m.treeIndex(s))){
                ((IncrementalQuadTree)n.owner).refresh(m);
            }else{
                m.treeLink(s, null, 0);
                stale = true;
            }
        }
        if(stale){
            updateFence(m);
        }
    }

    /**
     * Recomputes the object's fence: the intersection of the loose bounds of every node it is stored in.
     * As long as its hitbox stays inside the fence, no tree needs to know that it moved.
     */
    protected static void updateFence(Member m){
        float x0 = -inf, y0 = -inf, x1 = inf, y1 = inf;
        for(int s = 0; s < slots; s++){
            Node n = m.treeNode(s);
            if(n == null || n.parent == null) continue; //the root holds anything
            x0 = Math.max(x0, n.lx0);
            y0 = Math.max(y0, n.ly0);
            x1 = Math.min(x1, n.lx1);
            y1 = Math.min(y1, n.ly1);
        }
        m.treeFence(x0, y0, x1, y1);
    }

    //endregion
    //region queries

    /** Tree accessibility for the calling thread; see {@link #access()}. */
    protected static final int accessEmpty = 0, accessOwner = 1, accessForeign = 2;

    /**
     * @return {@link #accessOwner} for the owner thread, {@link #accessForeign} for any other thread (which must take the
     * consistent read-only path), or {@link #accessEmpty} if the tree was never mutated: then it is empty, and that is a
     * consistent answer for any thread, as the owner is set before the first change.
     */
    protected int access(){
        Thread owner = thread;
        return owner == null ? accessEmpty : owner == Thread.currentThread() ? accessOwner : accessForeign;
    }

    protected void begin(){
        iterating++;
    }

    protected void end(){
        if(--iterating == 0 && pendingOps.size > 0) flush();
    }

    /**
     * Off-thread read: collects the query results (or every object, if all is set) from a single version of the tree.
     * Never touches the owner's scratch state or deferral queue. Retries while the owner is changing the structure; as the
     * owner only holds the lock for the duration of a single structural change, this never waits on anything the owner
     * might be blocked on.
     */
    protected Seq<T> readForeign(float x, float y, float width, float height, boolean all){
        foreignReads.incrementAndGet();
        logForeign("query");
        Seq<T> out = new Seq<>(false);
        Rect r = new Rect();
        for(int attempt = 0; ; attempt++){
            int before = (int)seqHandle.getAcquire(this);
            if((before & 1) == 0){
                out.clear();
                boolean torn = false;
                try{
                    if(all) getObjects(root, out);
                    else intersect(root, r, x, y, width, height, out);
                }catch(RuntimeException e){
                    //a read racing a structural change may see inconsistent state; the sequence check below rejects it anyway
                    torn = true;
                }
                //all reads above happen before the sequence is read again
                VarHandle.acquireFence();
                if(!torn && (int)seqHandle.getOpaque(this) == before) return out;
            }
            foreignRetries.incrementAndGet();
            if(attempt < 64) Thread.onSpinWait();
            else if(attempt < 128) Thread.yield();
            else LockSupport.parkNanos(20_000);
        }
    }

    /** Logs each distinct off-thread call site once, so they can be audited. Does nothing unless {@link #logForeignAccess} is set. */
    protected static void logForeign(String kind){
        if(!logForeignAccess) return;
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        StringBuilder key = new StringBuilder(kind).append(" from ").append(Thread.currentThread().getName());
        //skip getStackTrace, logForeign and frames of this class
        int frames = 0;
        for(StackTraceElement e : trace){
            if(e.getClassName().equals(IncrementalQuadTree.class.getName()) || e.getClassName().equals(Thread.class.getName())) continue;
            key.append("\n    at ").append(e);
            if(++frames >= 8) break;
        }
        String k = key.toString();
        synchronized(loggedCallers){
            if(!loggedCallers.add(k)) return;
        }
        Log.warn("[IncrementalQuadTree] off-thread @", k);
    }

    @Override
    public void intersect(float x, float y, float width, float height, Cons<T> out){
        int access = access();
        if(access == accessEmpty) return;
        if(access == accessForeign){
            Seq<T> found = readForeign(x, y, width, height, false);
            for(int i = 0; i < found.size; i++) out.get(found.get(i));
            return;
        }
        if(root.count == 0) return;
        begin();
        try{
            if(shuffleResults){
                Seq<T> found = shuffled(x, y, width, height);
                for(int i = 0; i < found.size; i++) out.get(found.get(i));
            }else{
                intersect(root, qr, x, y, width, height, out);
            }
        }finally{
            end();
        }
    }

    /** @return the query results in random order; see {@link #shuffleResults}. */
    protected Seq<T> shuffled(float x, float y, float width, float height){
        Seq<T> found = new Seq<>(false);
        intersect(root, new Rect(), x, y, width, height, found);
        Object[] items = found.items;
        for(int i = found.size - 1; i > 0; i--){
            int j = shuffleRandom.nextInt(i + 1);
            Object tmp = items[i];
            items[i] = items[j];
            items[j] = tmp;
        }
        return found;
    }

    protected void intersect(Node n, Rect qr, float x, float y, float width, float height, Cons<T> out){
        Object[] items = n.items;
        int size = n.size;
        for(int i = 0; i < size; i++){
            T item = (T)items[i];
            item.hitbox(qr);
            if(qr.overlaps(x, y, width, height)) out.get(item);
        }

        if(!n.leaf){
            Node c;
            if((c = n.bl).count > 0 && c.overlaps(x, y, width, height)) intersect(c, qr, x, y, width, height, out);
            if((c = n.br).count > 0 && c.overlaps(x, y, width, height)) intersect(c, qr, x, y, width, height, out);
            if((c = n.tl).count > 0 && c.overlaps(x, y, width, height)) intersect(c, qr, x, y, width, height, out);
            if((c = n.tr).count > 0 && c.overlaps(x, y, width, height)) intersect(c, qr, x, y, width, height, out);
        }
    }

    @Override
    public boolean intersect(float x, float y, float width, float height, Boolf<T> out){
        int access = access();
        if(access == accessEmpty) return false;
        if(access == accessForeign){
            Seq<T> found = readForeign(x, y, width, height, false);
            for(int i = 0; i < found.size; i++){
                if(out.get(found.get(i))) return true;
            }
            return false;
        }
        if(root.count == 0) return false;
        begin();
        try{
            if(shuffleResults){
                Seq<T> found = shuffled(x, y, width, height);
                for(int i = 0; i < found.size; i++){
                    if(out.get(found.get(i))) return true;
                }
                return false;
            }
            return intersect(root, qr, x, y, width, height, out);
        }finally{
            end();
        }
    }

    protected boolean intersect(Node n, Rect qr, float x, float y, float width, float height, Boolf<T> out){
        Object[] items = n.items;
        int size = n.size;
        for(int i = 0; i < size; i++){
            T item = (T)items[i];
            item.hitbox(qr);
            if(qr.overlaps(x, y, width, height) && out.get(item)) return true;
        }

        if(!n.leaf){
            Node c;
            if((c = n.bl).count > 0 && c.overlaps(x, y, width, height) && intersect(c, qr, x, y, width, height, out)) return true;
            if((c = n.br).count > 0 && c.overlaps(x, y, width, height) && intersect(c, qr, x, y, width, height, out)) return true;
            if((c = n.tl).count > 0 && c.overlaps(x, y, width, height) && intersect(c, qr, x, y, width, height, out)) return true;
            if((c = n.tr).count > 0 && c.overlaps(x, y, width, height) && intersect(c, qr, x, y, width, height, out)) return true;
        }
        return false;
    }

    @Override
    public T find(float x, float y, float width, float height, Boolf<T> out){
        int access = access();
        if(access == accessEmpty) return null;
        if(access == accessForeign){
            Seq<T> found = readForeign(x, y, width, height, false);
            for(int i = 0; i < found.size; i++){
                if(out.get(found.get(i))) return found.get(i);
            }
            return null;
        }
        if(root.count == 0) return null;
        begin();
        try{
            if(shuffleResults){
                Seq<T> found = shuffled(x, y, width, height);
                for(int i = 0; i < found.size; i++){
                    if(out.get(found.get(i))) return found.get(i);
                }
                return null;
            }
            return find(root, qr, x, y, width, height, out);
        }finally{
            end();
        }
    }

    protected T find(Node n, Rect qr, float x, float y, float width, float height, Boolf<T> out){
        Object[] items = n.items;
        int size = n.size;
        for(int i = 0; i < size; i++){
            T item = (T)items[i];
            item.hitbox(qr);
            if(qr.overlaps(x, y, width, height) && out.get(item)) return item;
        }

        if(!n.leaf){
            Node c;
            T result;
            if((c = n.bl).count > 0 && c.overlaps(x, y, width, height) && (result = find(c, qr, x, y, width, height, out)) != null) return result;
            if((c = n.br).count > 0 && c.overlaps(x, y, width, height) && (result = find(c, qr, x, y, width, height, out)) != null) return result;
            if((c = n.tl).count > 0 && c.overlaps(x, y, width, height) && (result = find(c, qr, x, y, width, height, out)) != null) return result;
            if((c = n.tr).count > 0 && c.overlaps(x, y, width, height) && (result = find(c, qr, x, y, width, height, out)) != null) return result;
        }
        return null;
    }

    @Override
    public boolean any(float x, float y, float width, float height){
        int access = access();
        if(access == accessEmpty) return false;
        if(access == accessForeign) return readForeign(x, y, width, height, false).any();
        return root.count > 0 && any(root, x, y, width, height);
    }

    protected boolean any(Node n, float x, float y, float width, float height){
        Object[] items = n.items;
        int size = n.size;
        for(int i = 0; i < size; i++){
            T item = (T)items[i];
            item.hitbox(qr);
            if(qr.overlaps(x, y, width, height)) return true;
        }

        if(!n.leaf){
            Node c;
            if((c = n.bl).count > 0 && c.overlaps(x, y, width, height) && any(c, x, y, width, height)) return true;
            if((c = n.br).count > 0 && c.overlaps(x, y, width, height) && any(c, x, y, width, height)) return true;
            if((c = n.tl).count > 0 && c.overlaps(x, y, width, height) && any(c, x, y, width, height)) return true;
            if((c = n.tr).count > 0 && c.overlaps(x, y, width, height) && any(c, x, y, width, height)) return true;
        }
        return false;
    }

    @Override
    public void intersect(float x, float y, float width, float height, Seq<T> out){
        int access = access();
        if(access == accessEmpty) return;
        if(access == accessForeign){
            out.addAll(readForeign(x, y, width, height, false));
            return;
        }
        if(root.count == 0) return;
        if(shuffleResults) out.addAll(shuffled(x, y, width, height));
        else intersect(root, qr, x, y, width, height, out);
    }

    /** Also used by off-thread reads, so it tolerates inconsistent state: bounds-checked, null-skipping, and given its own rect. */
    protected void intersect(Node n, Rect r, float x, float y, float width, float height, Seq<T> out){
        Object[] items = n.items;
        int size = Math.min(n.size, items.length);
        for(int i = 0; i < size; i++){
            T item = (T)items[i];
            if(item == null) continue;
            item.hitbox(r);
            if(r.overlaps(x, y, width, height)) out.add(item);
        }

        if(!n.leaf){
            Node c;
            if((c = n.bl).count > 0 && c.overlaps(x, y, width, height)) intersect(c, r, x, y, width, height, out);
            if((c = n.br).count > 0 && c.overlaps(x, y, width, height)) intersect(c, r, x, y, width, height, out);
            if((c = n.tl).count > 0 && c.overlaps(x, y, width, height)) intersect(c, r, x, y, width, height, out);
            if((c = n.tr).count > 0 && c.overlaps(x, y, width, height)) intersect(c, r, x, y, width, height, out);
        }
    }

    @Override
    public void getObjects(Seq<T> out){
        int access = access();
        if(access == accessEmpty) return;
        if(access == accessForeign){
            out.addAll(readForeign(0, 0, 0, 0, true));
            return;
        }
        getObjects(root, out);
    }

    /** Also used by off-thread reads; see {@link #intersect(Node, Rect, float, float, float, float, Seq)}. */
    protected void getObjects(Node n, Seq<T> out){
        Object[] items = n.items;
        int size = Math.min(n.size, items.length);
        for(int i = 0; i < size; i++){
            if(items[i] != null) out.add((T)items[i]);
        }
        if(!n.leaf){
            if(n.bl.count > 0) getObjects(n.bl, out);
            if(n.br.count > 0) getObjects(n.br, out);
            if(n.tl.count > 0) getObjects(n.tl, out);
            if(n.tr.count > 0) getObjects(n.tr, out);
        }
    }

    //endregion

    /**
     * Checks every structural invariant, and that every object's current hitbox lies within its node's loose bounds.
     * For tests and debugging.
     * @return a description of the first problem, or null if the tree is consistent.
     */
    public @Nullable String validate(){
        int[] total = {0};
        String err = validate(root, total);
        if(err != null) return err;
        if(total[0] != members) return "member count " + members + " != stored objects " + total[0];
        return null;
    }

    protected @Nullable String validate(Node n, int[] total){
        int count = n.size;
        for(int i = 0; i < n.size; i++){
            T obj = (T)n.items[i];
            if(obj == null) return "null object in node";
            if(obj.treeNode(slot) != n || obj.treeIndex(slot) != i) return "bad membership link for " + obj;
            obj.hitbox(sr);
            if(n.parent != null && !n.contains(sr)) return "object " + obj + " outside its node's loose bounds";
        }
        total[0] += n.size;
        if(!n.leaf){
            for(Node c : new Node[]{n.bl, n.br, n.tl, n.tr}){
                String err = validate(c, total);
                if(err != null) return err;
                count += c.count;
            }
        }else if(n.bl != null){
            for(Node c : new Node[]{n.bl, n.br, n.tl, n.tr}){
                if(c.count != 0 || c.size != 0) return "objects below a leaf";
            }
        }
        if(count != n.count) return "subtree count " + n.count + " != " + count;
        return null;
    }

    /** A node of a {@link IncrementalQuadTree}. */
    public static final class Node{
        private static final Object[] empty = {};

        public final IncrementalQuadTree<?> owner;
        public final @Nullable Node parent;
        /** Tight cell. */
        public final float x, y, width, height, midX, midY;
        /** Loose bounds: everything stored here has its hitbox inside these, as of its last check. */
        public float lx0, ly0, lx1, ly1;
        /** Number of objects in this node and all nodes below it. */
        public int count;

        Object[] items = empty;
        int size;
        boolean leaf = true;
        @Nullable Node bl, br, tl, tr;

        Node(IncrementalQuadTree<?> owner, @Nullable Node parent, float x, float y, float width, float height){
            this.owner = owner;
            this.parent = parent;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            midX = x + width / 2f;
            midY = y + height / 2f;
            float mx = width * owner.looseness, my = height * owner.looseness;
            lx0 = x - mx;
            ly0 = y - my;
            lx1 = x + width + mx;
            ly1 = y + height + my;
        }

        boolean has(Object obj, int index){
            return index >= 0 && index < size && items[index] == obj;
        }

        boolean contains(Rect r){
            //NaN-safe: a NaN box is never contained, so it ends up in the root
            return r.x >= lx0 && r.y >= ly0 && r.x + r.width <= lx1 && r.y + r.height <= ly1;
        }

        boolean overlaps(float x, float y, float width, float height){
            return lx0 <= x + width && lx1 >= x && ly0 <= y + height && ly1 >= y;
        }

        Node child(float cx, float cy){
            return cx < midX ? (cy < midY ? bl : tl) : (cy < midY ? br : tr);
        }

        Node child(Rect r){
            return child(r.x + r.width / 2f, r.y + r.height / 2f);
        }

        void add(Object obj, int slot){
            if(size == items.length) items = java.util.Arrays.copyOf(items, Math.max(4, size * 2));
            items[size] = obj;
            ((Member)obj).treeLink(slot, this, size);
            size++;
        }

        void removeAt(int index, int slot){
            int last = --size;
            if(index != last){
                Object moved = items[last];
                items[index] = moved;
                ((Member)moved).treeLink(slot, this, index);
            }
            items[last] = null;
        }
    }

    /**
     * An object that can be stored in {@link IncrementalQuadTree}s. It must keep one membership link (node + index) per slot, and
     * should call {@link IncrementalQuadTree#moved(Member)} whenever its hitbox is no longer inside the fence given to {@link #treeFence}.
     */
    public interface Member extends QuadTreeObject{
        @Nullable Node treeNode(int slot);

        int treeIndex(int slot);

        void treeLink(int slot, @Nullable Node node, int index);

        /** Sets the region this object's hitbox can move within without leaving any of the nodes it is stored in. */
        void treeFence(float x0, float y0, float x1, float y1);
    }
}
