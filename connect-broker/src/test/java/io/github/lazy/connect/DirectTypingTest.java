package io.github.lazy.connect;

import android.app.Activity;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.inputmethod.*;
import java.util.ArrayList;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.robolectric.Shadows.shadowOf;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36,manifest=Config.NONE)
public final class DirectTypingTest {
    static final class Client implements DirectInput.Listener {
        final org.robolectric.android.controller.ActivityController<Activity> controller=Robolectric.buildActivity(Activity.class).setup();
        final Activity activity=controller.get();
        final DirectInput field=new DirectInput(activity,this);
        final ArrayList<String> commits=new ArrayList<>();
        int closed,deleted;
        Client(){
            activity.setContentView(field);
            field.arm(); field.requestFocus();
            shadowOf(Looper.getMainLooper()).idle();
            controller.windowFocusChanged(true);
        }
        InputConnection connection(){return field.onCreateInputConnection(new EditorInfo());}
        public boolean accept(String s){commits.add(s);return true;}
        public void close(){closed++;field.disarm();}
        public void localDelete(){deleted++;}
    }
    @Test public void composingIsLocalCandidateCommitsExactlyOnce(){
        Client c=new Client();
        InputConnection ic=c.connection();
        assertTrue(ic.setComposingText("ni",1));
        assertTrue(ic.setComposingText("nihao",1));
        assertTrue(c.commits.isEmpty());
        assertTrue(ic.commitText("你好",1));
        assertEquals(java.util.List.of("你好"),c.commits);
        assertEquals("\u200b",c.field.getText().toString());
        assertFalse(c.field.composing());
        ic.finishComposingText();
        assertEquals(1,c.commits.size());
        assertTrue(ic.commitText("测试",1,new TextAttribute.Builder().build()));
        assertEquals(java.util.List.of("你好","测试"),c.commits);
    }
    @Test public void doneAndOldConnectionCannotSend(){
        Client c=new Client();
        InputConnection old=c.connection();
        assertTrue(old.performEditorAction(EditorInfo.IME_ACTION_DONE));
        assertEquals(1,c.closed);
        assertFalse(old.commitText("a",1));
        c.field.arm();
        assertFalse(old.commitText("b",1));
        assertTrue(c.commits.isEmpty());
        assertTrue(c.connection().commitText("c",1));
        assertEquals(java.util.List.of("c"),c.commits);
    }
    @Test public void softEnterAndDeleteNeverSubmitKeys(){
        Client c=new Client();
        InputConnection ic=c.connection();
        assertTrue(ic.deleteSurroundingText(1,0));
        assertEquals(1,c.deleted);
        assertTrue(ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER)));
        assertEquals(1,c.closed);
        assertTrue(c.commits.isEmpty());
    }
    @Test public void groupedCommitsConsumedAtMostOnce(){
        TypingBurst b=new TypingBurst();
        assertTrue(b.append("one","你",0));
        assertTrue(b.append("one","好a",10));
        assertTrue(b.erase());
        assertEquals("你好",b.take("one",265));
        assertEquals("",b.take("one",270));
        assertFalse(b.erase());
    }
    @Test public void emojiSpacerAndBackspace(){
        Client c=new Client();
        InputConnection ic=c.connection();
        assertTrue(ic.commitText("\u200b😸",1));
        assertEquals(java.util.List.of("😸"),c.commits);
        assertTrue(ic.deleteSurroundingTextInCodePoints(1,0));
        assertTrue(ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DEL)));
        assertTrue(ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DEL)));
        assertEquals(2,c.deleted);
        assertTrue(ic.setComposingText("ni",1));
        ic.deleteSurroundingText(1,0);
        assertEquals(2,c.deleted);
        c.close();
        assertFalse(ic.deleteSurroundingText(1,0));
        assertEquals(2,c.deleted);
    }
    @Test public void unicodeManualOnlyAndClusterRemoval(){
        TypingBurst b=new TypingBurst();
        assertTrue(b.append("one","字😸👩‍💻",15));
        assertTrue(b.erase());
        assertEquals("字😸",b.take("one",250));
        assertFalse(ManualInput.printable("x\ud800"));
        assertFalse(ManualInput.printable("\udc00"));
        assertFalse(ManualInput.printable("😸\u202e"));
        assertFalse(ManualInput.printable("😸\r"));
        assertFalse(Suggestion.printable("😸"));
    }
    @Test public void tailRemoteMouseGain(){
        assertEquals(1,VirtualPointer.mouseGain(350,0),1e-6);
        assertEquals(2.3,VirtualPointer.mouseGain(1200,2),1e-6);
        assertEquals(1.7,VirtualPointer.mouseGain(800,0.62),1e-6);
        VirtualPointer p=new VirtualPointer();
        p.begin(12,20);
        p.move(22,20,400,200,100,1);
        p.move(32,20,400,200,105,1);
        assertEquals(575,p.x());
    }
    @Test public void changedExpiredOrCancelledDraftIsDropped(){
        TypingBurst b=new TypingBurst();
        assertTrue(b.append("one","ab",30));
        assertEquals("",b.take("two",100));
        assertTrue(b.append("one","ab",200));
        assertEquals("",b.take("one",1300));
        assertTrue(b.append("one","abc",1500));
        b.clear();
        assertEquals("",b.take("one",1700));
        assertFalse(b.append("one","bad\n",2000));
        assertFalse(b.append("one","a".repeat(101),2100));
        assertTrue(b.append("one","a".repeat(99),2200));
        assertFalse(b.append("one","bb",2220));
        assertFalse(b.active());
    }
}
