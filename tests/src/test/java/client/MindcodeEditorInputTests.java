package client;

import arc.*;
import arc.input.*;
import arc.scene.*;
import mindustry.client.mindcode.ui.*;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

/** Drives the editor through a real Scene, the way the game delivers keyboard input. */
public class MindcodeEditorInputTests{
    @BeforeAll
    static void launch(){
        if(Core.graphics == null) new arc.backend.headless.HeadlessApplication(new ApplicationListener(){}, t -> { throw new RuntimeException(t); });
        if(Core.gl == null) Core.gl = (arc.graphics.GL20)java.lang.reflect.Proxy.newProxyInstance(MindcodeEditorInputTests.class.getClassLoader(), new Class[]{arc.graphics.GL20.class}, (p, m, a) -> m.getReturnType().isPrimitive() ? (m.getReturnType() == boolean.class ? (Object)false : (Object)0) : null);
    }

    @Test
    void typingReachesBuffer(){
        Core.settings.put("mindcode-autocomplete", false);
        if(mindustry.ui.Styles.defaultField == null) { mindustry.ui.Styles.defaultField = new arc.scene.ui.TextField.TextFieldStyle(); mindustry.ui.Styles.defaultField.font = new arc.graphics.g2d.Font(new arc.graphics.g2d.Font.FontData(), arc.struct.Seq.with(new arc.graphics.g2d.TextureRegion()), false); }
        if(mindustry.gen.Tex.whiteui == null) mindustry.gen.Tex.whiteui = new arc.scene.style.TextureRegionDrawable(new arc.graphics.g2d.TextureRegion());
        Scene scene = new Scene();
        Core.scene = scene;
        MindcodeCodeEditor editor = new MindcodeCodeEditor();
        scene.add(editor);
        editor.setSize(500, 300);
        editor.setText("");
        assertTrue(scene.setKeyboardFocus(editor));
        assertSame(editor, scene.getKeyboardFocus());
        //the SDL backend only enables text input (keyTyped) and the game only suppresses hotkeys for TextFields
        assertTrue(scene.hasField());
        scene.keyTyped('a');
        scene.keyTyped('b');
        assertEquals("ab", editor.getText());
    }
}
