package mindustry.entities.comp;

import arc.func.*;
import arc.math.*;
import arc.math.geom.*;
import arc.math.geom.QuadTree.*;
import arc.util.*;
import mindustry.annotations.Annotations.*;
import mindustry.entities.*;
import mindustry.gen.*;

@Component
abstract class HitboxComp implements Posc, Sized, QuadTreeObject, IncrementalQuadTree.Member{
    @Import float x, y;

    transient float lastX, lastY, deltaX, deltaY, hitSize;

    // Client related: spatial tree membership (one link per IncrementalQuadTree slot) and the region the hitbox can move in without
    // any tree having to know about it. See IncrementalQuadTree.
    transient @Nullable IncrementalQuadTree.Node treeNode0, treeNode1;
    transient int treeIndex0, treeIndex1;
    transient float treeFenceX0 = Float.NEGATIVE_INFINITY, treeFenceY0 = Float.NEGATIVE_INFINITY, treeFenceX1 = Float.POSITIVE_INFINITY, treeFenceY1 = Float.POSITIVE_INFINITY;

    // Client related: runs after every other component's update, so the spatial trees see where this entity ended up
    @Override
    @MethodPriority(100)
    public void update(){
        checkTreeFence();
    }

    // Client related: catches teleports and pushes (trns(), move() and physics all go through set())
    @MethodPriority(100)
    public void set(float x, float y){
        checkTreeFence();
    }

    void checkTreeFence(){
        float h = hitSize / 2f;
        if(!(x - h >= treeFenceX0 && x + h <= treeFenceX1 && y - h >= treeFenceY0 && y + h <= treeFenceY1)){
            IncrementalQuadTree.moved(this);
        }
    }

    @Override
    public @Nullable IncrementalQuadTree.Node treeNode(int slot){
        return slot == 0 ? treeNode0 : treeNode1;
    }

    @Override
    public int treeIndex(int slot){
        return slot == 0 ? treeIndex0 : treeIndex1;
    }

    @Override
    public void treeLink(int slot, @Nullable IncrementalQuadTree.Node node, int index){
        if(slot == 0){
            treeNode0 = node;
            treeIndex0 = index;
        }else{
            treeNode1 = node;
            treeIndex1 = index;
        }
    }

    @Override
    public void treeFence(float x0, float y0, float x1, float y1){
        treeFenceX0 = x0;
        treeFenceY0 = y0;
        treeFenceX1 = x1;
        treeFenceY1 = y1;
    }

    @Override
    public void add(){
        updateLastPosition();
    }

    @Override
    public void afterRead(){
        updateLastPosition();
    }

    @Override
    public float hitSize(){
        return hitSize;
    }

    void getCollisions(Cons<QuadTree> consumer){

    }

    void updateLastPosition(){
        deltaX = x - lastX;
        deltaY = y - lastY;
        lastX = x;
        lastY = y;
    }

    void collision(Hitboxc other, float x, float y){

    }

    float deltaLen(){
        return Mathf.len(deltaX, deltaY);
    }

    float deltaAngle(){
        return Mathf.angle(deltaX, deltaY);
    }

    boolean collides(Hitboxc other){
        return true;
    }

    @Override
    public void hitbox(Rect rect){
        rect.setCentered(x, y, hitSize, hitSize);
    }

    public void hitboxTile(Rect rect){
        //tile hitboxes are never bigger than a tile, otherwise units get stuck
        float size = Math.min(hitSize * 0.66f, 7.8f);
        //TODO: better / more accurate version is
        //float size = hitSize * 0.85f;
        //- for tanks?
        rect.setCentered(x, y, size, size);
    }
}
