package mindustry.client.ui;

import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.scene.style.*;
import arc.scene.ui.layout.*;

/**
 * A plate with its top left and bottom right corners cut off, drawn without a sprite. The cut marks something that can be
 * pressed or that floats above the rest; plain containers stay square. A lip along the bottom edge gives raised plates
 * thickness, and leaving it out makes them look pressed in.
 */
public class Plate extends BaseDrawable{
    private static final float maxCut = 10f, lipHeight = 3f;

    private final Color fill;
    private final Color lip;
    private final boolean raised;
    private Color outline;

    public Plate(Color fill, boolean raised){
        this.fill = fill.cpy();
        this.lip = fill.cpy().mul(0.62f, 0.62f, 0.62f, 1f);
        this.raised = raised;
    }

    /** Adds an edge, for plates that lie on something about as dark as they are. */
    public Plate outline(Color color){
        outline = color.cpy();
        return this;
    }

    /** Takes over the insets and minimum size of {@code base}, so layouts do not shift. */
    public Plate metrics(Drawable base){
        setLeftWidth(base.getLeftWidth());
        setRightWidth(base.getRightWidth());
        setTopHeight(base.getTopHeight());
        setBottomHeight(base.getBottomHeight());
        setMinWidth(base.getMinWidth());
        setMinHeight(base.getMinHeight());
        return this;
    }

    public Plate insets(float amount){
        float scaled = Scl.scl(amount);
        setLeftWidth(scaled);
        setRightWidth(scaled);
        setTopHeight(scaled);
        setBottomHeight(scaled);
        return this;
    }

    @Override
    public void draw(float x, float y, float width, float height){
        float previous = Draw.getColor().toFloatBits();
        float r = Draw.getColor().r, g = Draw.getColor().g, b = Draw.getColor().b, a = Draw.getColor().a;

        if(raised){
            float thickness = Scl.scl(lipHeight);
            Draw.color(lip.r * r, lip.g * g, lip.b * b, lip.a * a);
            shape(x, y, width, height);
            y += thickness;
            height -= thickness;
        }
        if(outline != null){
            float stroke = Scl.scl(2f);
            Draw.color(outline.r * r, outline.g * g, outline.b * b, outline.a * a);
            shape(x, y, width, height);
            x += stroke;
            y += stroke;
            width -= stroke * 2f;
            height -= stroke * 2f;
        }
        Draw.color(fill.r * r, fill.g * g, fill.b * b, fill.a * a);
        shape(x, y, width, height);
        Draw.color(previous);
    }

    @Override
    public void draw(float x, float y, float originX, float originY, float width, float height, float scaleX, float scaleY, float rotation){
        draw(x, y, width * scaleX, height * scaleY);
    }

    private static void shape(float x, float y, float w, float h){
        float cut = Math.min(Scl.scl(maxCut), Math.min(w, h) * 0.25f);
        Fill.quad(x, y, x, y + h - cut, x + cut, y + h, x + cut, y);
        Fill.crect(x + cut, y, w - cut * 2f, h);
        Fill.quad(x + w - cut, y, x + w - cut, y + h, x + w, y + h, x + w, y + cut);
    }
}
