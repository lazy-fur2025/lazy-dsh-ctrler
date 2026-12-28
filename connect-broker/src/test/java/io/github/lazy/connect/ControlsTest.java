package io.github.lazy.connect;

import android.app.Activity;
import android.os.Looper;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.robolectric.Shadows.shadowOf;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36,manifest=Config.NONE)
public final class ControlsTest {
    @Test public void pointerStartsCenteredAndDragsRelatively(){
        VirtualPointer p=new VirtualPointer();
        assertEquals(500,p.x()); assertEquals(500,p.y());
        p.begin(32,28);
        assertTrue(p.move(92,8,600,200));
        assertEquals(600,p.x()); assertEquals(400,p.y());
        p.cancel();
        assertFalse(p.move(120,8,600,200));
        p.begin(5,5); p.move(5,25,600,200);
        assertEquals(600,p.x()); assertEquals(500,p.y());
    }
    @Test public void pointerBoundsCancellationAndReset(){
        VirtualPointer p=new VirtualPointer();
        p.begin(120,4);
        p.move(0,100,140,100);
        assertEquals(0,p.x()); assertEquals(1000,p.y());
        assertFalse(p.move(0,0,0,64));
        assertFalse(p.move(5,6,140,100));
        p.reset(); assertEquals(500,p.x()); assertEquals(500,p.y());
        p.begin(Float.NaN,0);
        assertFalse(p.move(10,10,100,100));
    }
    private static final class Fixture {
        final Activity a=Robolectric.buildActivity(Activity.class).setup().get();
        final EditText field=new EditText(a);
        final Button submit=new Button(a);
        final KeyboardEntry editor;
        boolean allowed=true;
        int submissions;
        Fixture(){
            LinearLayout box=new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setFocusableInTouchMode(true);
            box.addView(field); box.addView(submit);
            submit.setOnClickListener(v->submissions++);
            a.setContentView(box);
            editor=new KeyboardEntry(field,submit,()->allowed);
            box.requestFocus();
            shadowOf(Looper.getMainLooper()).idle();
        }
    }
    @Test public void keyboardFocusAndDoneDoNotSubmit(){
        Fixture f=new Fixture();
        f.field.setText("你好");
        assertTrue(f.editor.open());
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(f.field.hasFocus());
        assertEquals(2,f.field.getSelectionStart());
        f.field.onEditorAction(EditorInfo.IME_ACTION_DONE);
        assertFalse(f.field.hasFocus());
        assertEquals(0,f.submissions);
        assertEquals("你好",f.field.getText().toString());
    }
    @Test public void keyboardBlockedOrCancelled(){
        Fixture f=new Fixture();
        f.allowed=false;
        assertFalse(f.editor.open());
        f.allowed=true; f.field.setEnabled(false);
        assertFalse(f.editor.open());
        f.field.setEnabled(true); assertTrue(f.editor.open());
        f.allowed=false; f.editor.dismiss();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(f.field.hasFocus());
        assertFalse(f.editor.open());
        assertEquals(0,f.submissions);
    }
}
