package mindustry.client.ui;

import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.ui.layout.*;
import arc.util.*;

/** A pill shaped on/off switch whose knob slides between states. Reads its state from a supplier, so it follows external changes. */
public class ToggleSwitch extends Element{
    private final Boolp state;
    private float t;
    public boolean hovered;

    public ToggleSwitch(Boolp state){
        this.state = state;
        t = state.get() ? 1f : 0f;
    }

    @Override
    public void act(float delta){
        super.act(delta);
        t = Mathf.approachDelta(t, state.get() ? 1f : 0f, 0.14f);
    }

    @Override
    public float getPrefWidth(){
        return Scl.scl(46f);
    }

    @Override
    public float getPrefHeight(){
        return Scl.scl(26f);
    }

    @Override
    public void draw(){
        float h = height, r = h / 2f, a = parentAlpha;
        Color track = Tmp.c1.set(ClientTheme.pressed).lerp(ClientTheme.accent, Interp.smooth.apply(t));
        if(hovered) track.lerp(Color.white, 0.12f);
        Draw.color(track.r, track.g, track.b, a);
        Fill.rect(x + width / 2f, y + r, width - h, h);
        Fill.circle(x + r, y + r, r);
        Fill.circle(x + width - r, y + r, r);

        float kr = r - Scl.scl(3f), kx = Mathf.lerp(x + r, x + width - r, Interp.smooth.apply(t));
        Draw.color(Tmp.c2.set(ClientTheme.muted).lerp(ClientTheme.surface, Interp.smooth.apply(t)).a(a)); // Light knob on the dark track, dark knob on the accent
        Fill.circle(kx, y + r, kr);
        Draw.reset();
    }
}
