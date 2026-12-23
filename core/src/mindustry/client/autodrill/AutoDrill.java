package mindustry.client.autodrill;

import arc.*;
import arc.func.*;
import arc.graphics.g2d.*;
import arc.input.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.client.ui.*;
import mindustry.content.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.input.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.world.*;
import mindustry.world.blocks.production.*;

import static arc.Core.bundle;
import static mindustry.Vars.*;

/**
 * Automatically fills resource patches with drills. Ported from the AutoDrill mod by Pointifix
 * (https://github.com/Pointifix/AutoDrill).
 * Toggle with {@link Binding#autoDrill}, then tap an ore tile and pick a drill. Special floors (heat, vents,
 * liquids...) offer the blocks that need them, see {@link TileFill}.
 */
public class AutoDrill {
    private static final float iconSize = 32f, arrowSize = 44f, panelWidth = 260f;

    public static boolean enabled = false;

    private static @Nullable Tile selectedTile;
    private static final Table panel = new Table(Tex.pane);
    private static boolean initialized = false;

    /** A drill option: the block, which kind of layout it produces, and how to run it. */
    private record Option(Block block, String layoutKey, Boolf<Tile> available, @Nullable Cons<Direction> directional, @Nullable Runnable direct){}

    private static final Seq<Option> options = new Seq<>();

    /** Called from Client.initialize(), which runs before content and UI exist, so defer real setup. */
    public static void init(){
        Events.on(EventType.ClientLoadEvent.class, e -> setup());
    }

    private static void setup(){
        if(initialized) return;
        initialized = true;

        options.addAll(
            bridge(Blocks.mechanicalDrill),
            bridge(Blocks.pneumaticDrill),
            optimized(Blocks.laserDrill, true),
            optimized(Blocks.blastDrill, true),
            new Option(Blocks.plasmaBore, "wall", t -> {
                BeamDrill bore = (BeamDrill)Blocks.plasmaBore;
                return bore.environmentBuildable() && bore.unlockedNow() && t.wallDrop() != null && t.wallDrop().hardness <= bore.tier;
            }, d -> WallDrill.fill(selectedTile, (BeamDrill)Blocks.plasmaBore, d), null),
            optimized(Blocks.impactDrill, false),
            optimized(Blocks.eruptionDrill, false)
        );
        // Blocks that only work on specific floors: thermal generators, condensers, oil extractors, pumps...
        for(Block block : TileFill.blocks()){
            options.add(new Option(block, "tile", t -> TileFill.canUse(block, t), null, () -> TileFill.fill(selectedTile, block)));
        }

        panel.visible = false;
        panel.touchable = arc.scene.event.Touchable.enabled;
        panel.update(() -> {
            if(state.isMenu() || selectedTile == null){
                panel.visible = false;
                return;
            }
            reposition();
        });
        Core.scene.root.addChildAt(0, panel);

        // Status hint at the top of the screen while active
        ui.hudGroup.fill(t -> {
            t.top().table(Styles.black6, s -> {
                s.margin(6f, 12f, 6f, 12f);
                s.image(Blocks.mechanicalDrill.uiIcon).size(20f).padRight(8f);
                s.label(() -> bundle.format("client.autodrill.hint", Binding.describe(Binding.autoDrill))).color(Pal.accent);
            }).padTop(Core.scene.marginTop + 60f);
            t.visible(() -> enabled && !state.isMenu() && ui.hudfrag.shown);
        });

        Events.on(EventType.TapEvent.class, event -> {
            if(!enabled || event.player != player || event.tile == null) return;
            open(event.tile);
        });

        Events.on(EventType.ResetEvent.class, e -> {
            enabled = false;
            close();
        });

        // Close the panel when clicking elsewhere
        Core.input.addProcessor(new InputProcessor(){
            @Override
            public boolean touchDown(int screenX, int screenY, int pointer, KeyCode button){
                if(panel.visible && !panel.hasMouse()) close();
                return false;
            }

            @Override
            public boolean keyDown(KeyCode key){
                if(key == KeyCode.escape && panel.visible){
                    close();
                    return true;
                }
                return false;
            }
        });
    }

    private static Option bridge(Block block){
        return new Option(block, "bridge", t -> canMine(block, t), d -> BridgeDrill.fill(selectedTile, (Drill)block, d), null);
    }

    private static Option optimized(Block block, boolean extras){
        return new Option(block, extras ? "optimized" : "optimized-plain", t -> canMine(block, t), null, () -> OptimizationDrill.fill(selectedTile, (Drill)block, extras));
    }

    private static boolean canMine(Block block, Tile tile){
        return block.environmentBuildable() && block.unlockedNow() && ((Drill)block).canMine(tile);
    }

    public static void toggle(){
        if(!initialized) return;
        enabled = !enabled;
        close();
        Notify.toast(bundle.get("client.autodrill") + ": " + bundle.get(enabled ? "mod.enabled" : "mod.disabled"), 1f);
    }

    private static void close(){
        panel.visible = false;
        selectedTile = null;
    }

    private static @Nullable Item resource(Tile tile){
        Item wall = tile.wallDrop();
        return wall != null ? wall : tile.drop();
    }

    private static void open(Tile tile){
        Seq<Option> available = options.select(o -> o.available.get(tile));
        if(available.isEmpty()){
            close();
            return;
        }
        selectedTile = tile;
        buildDrillList(available);
        panel.visible = true;
        reposition();
        Fx.tapBlock.at(tile.worldx(), tile.worldy());
    }

    private static void header(Table t, Cons<Table> left, @Nullable Runnable onBack){
        t.table(h -> {
            h.left();
            if(onBack != null){
                h.button(Icon.left, Styles.clearNonei, onBack).size(32f).padRight(4f);
            }
            left.get(h);
            h.add().growX();
            h.button(Icon.cancel, Styles.clearNonei, AutoDrill::close).size(32f);
        }).growX().row();
        t.image().color(ClientTheme.rule()).height(3f).growX().padTop(4f).padBottom(6f).row();
    }

    private static void buildDrillList(Seq<Option> available){
        panel.clearChildren();
        panel.margin(8f);
        Item item = resource(selectedTile);

        panel.table(t -> {
            t.defaults().growX();
            header(t, h -> {
                if(item != null){
                    h.image(item.uiIcon).size(24f).padRight(6f);
                    h.add(item.localizedName).color(item.color).left();
                }else if(selectedTile.floor().uiIcon != null && selectedTile.floor().uiIcon.found()){ // Special floor such as heat vents or water
                    h.image(selectedTile.floor().uiIcon).size(24f).padRight(6f);
                    h.add(selectedTile.floor().localizedName).color(Pal.accent).left();
                }else{
                    h.add("@client.autodrill").color(ClientTheme.heading()).left();
                }
            }, null);

            for(Option o : available){
                t.button(b -> {
                    b.left().margin(4f, 6f, 4f, 6f);
                    b.image(o.block.uiIcon).size(iconSize).padRight(10f);
                    b.table(info -> {
                        info.left();
                        info.add(o.block.localizedName).left().row();
                        info.add(bundle.get("client.autodrill.layout." + o.layoutKey)).color(Pal.lightishGray).fontScale(0.8f).left();
                    }).growX();
                    if(o.directional != null) b.image(Icon.rightSmall).color(Pal.gray).size(20f);
                }, Styles.flatt, () -> choose(o)).height(52f).padBottom(2f).row();
            }
        }).width(panelWidth);

        panel.pack();
    }

    private static void buildDirectionPicker(Option o){
        panel.clearChildren();
        panel.margin(8f);
        Seq<Option> available = options.select(x -> selectedTile != null && x.available.get(selectedTile));

        panel.table(t -> {
            t.defaults().growX();
            header(t, h -> {
                h.image(o.block.uiIcon).size(24f).padRight(6f);
                h.add("@client.autodrill.direction").color(ClientTheme.heading()).left();
            }, () -> {
                buildDrillList(available);
                reposition();
            });

            t.table(g -> {
                g.defaults().size(arrowSize).pad(2f);
                g.add();
                g.button(Icon.up, Styles.squarei, () -> run(o, Direction.UP));
                g.add().row();
                g.button(Icon.left, Styles.squarei, () -> run(o, Direction.LEFT));
                g.image(o.block.uiIcon).scaling(Scaling.fit).pad(6f);
                g.button(Icon.right, Styles.squarei, () -> run(o, Direction.RIGHT)).row();
                g.add();
                g.button(Icon.down, Styles.squarei, () -> run(o, Direction.DOWN));
                g.add();
            }).fill(false, false).center().padTop(2f).row();

            t.add("@client.autodrill.direction.hint").color(Pal.lightishGray).fontScale(0.8f).wrap().center().padTop(6f).get().setAlignment(Align.center);
        }).width(panelWidth);

        panel.pack();
    }

    private static void choose(Option o){
        if(o.directional != null){
            buildDirectionPicker(o);
            reposition();
        }else{
            execute(o.block, o.direct);
        }
    }

    private static void run(Option o, Direction d){
        execute(o.block, () -> o.directional.get(d));
    }

    private static void execute(Block block, Runnable action){
        enabled = false;
        panel.visible = false;
        try{
            Util.lastCommitted = 0;
            action.run();
            // Obstacles can leave nothing placeable or routable: say so instead of failing silently
            if(Util.lastCommitted == 0) Notify.toast(bundle.get("client.autodrill.nothing"), 2f);
        }catch(Exception e){
            Log.err("[AutoDrill] Failed to fill with " + block.name, e);
            ui.showException(e);
        }
        enabled = true;
        selectedTile = null;
    }

    private static void reposition(){
        if(selectedTile == null) return;
        Vec2 v = Core.camera.project(selectedTile.worldx(), selectedTile.worldy() + tilesize);
        float w = panel.getPrefWidth(), h = panel.getPrefHeight();
        float x = Mathf.clamp(v.x - w / 2f, 0f, Core.scene.getWidth() - w);
        float y = v.y + 4f;
        // Flip below the tile when there's no room above
        if(y + h > Core.scene.getHeight()) y = Core.camera.project(selectedTile.worldx(), selectedTile.worldy() - tilesize).y - h - 4f;
        panel.setBounds(x, Mathf.clamp(y, 0f, Core.scene.getHeight() - h), w, h);
    }

    /** World-space feedback: outlines the hovered/selected resource tile. Called from Client.draw(). */
    public static void draw(){
        if(!initialized || state.isMenu()) return;

        if(selectedTile != null && panel.visible){
            Draw.z(Layer.overlayUI);
            Lines.stroke(1.5f, Pal.accent);
            Lines.square(selectedTile.worldx(), selectedTile.worldy(), tilesize / 2f + Mathf.absin(4f, 1f));
            Draw.reset();
            return;
        }

        if(!enabled || mobile || Core.scene.hasMouse()) return;
        Tile hover = world.tileWorld(Core.input.mouseWorld().x, Core.input.mouseWorld().y);
        if(hover == null) return;

        boolean usable = options.contains(o -> o.available.get(hover));
        if(!usable && resource(hover) == null) return; // Plain ground, nothing to show
        Draw.z(Layer.overlayUI);
        Lines.stroke(1f, usable ? Pal.accent : Pal.remove);
        Lines.square(hover.worldx(), hover.worldy(), tilesize / 2f);
        Draw.reset();
    }
}
