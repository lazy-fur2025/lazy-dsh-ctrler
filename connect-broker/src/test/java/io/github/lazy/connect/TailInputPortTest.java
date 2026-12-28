package io.github.lazy.connect;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.TextAttribute;
import android.widget.FrameLayout;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

// TailRemote input-soft-keyboard.js regression port: compositionend-only
// flush, adjacent commit dedupe, stale/cancelled drops and local deletion.
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class TailInputPortTest {
    private static final String SPACER = "\u200b";
    private ActivityController<Activity> controller;
    private Activity activity;
    private DirectInput input;
    private Listener listener;

    private static final class Listener implements DirectInput.Listener {
        final StringBuilder accepted = new StringBuilder();
        int closes, deletes;
        @Override public boolean accept(String committed) { accepted.append(committed); return true; }
        @Override public void close() { closes++; }
        @Override public void localDelete() { deletes++; }
    }

    @Before public void setUp() {
        controller = Robolectric.buildActivity(Activity.class).create();
        activity = controller.get();
        listener = new Listener();
        input = new DirectInput(activity, listener);
        input.setFocusableInTouchMode(true);
        FrameLayout root = new FrameLayout(activity);
        root.addView(input, new FrameLayout.LayoutParams(400, 80));
        activity.setContentView(root);
        controller.start().resume().visible().windowFocusChanged(true);
        input.arm();
        assertTrue(input.requestFocus());
        idle();
        assertTrue(input.isAttachedToWindow());
        assertTrue(input.hasFocus());
        assertTrue(input.hasWindowFocus());
    }

    @After public void tearDown() {
        controller.pause().stop().destroy();
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private InputConnection connect() {
        EditorInfo info = new EditorInfo();
        InputConnection connection = input.onCreateInputConnection(info);
        assertNotNull(connection);
        return connection;
    }

    @Test public void finishComposingTextFlushesOnceLikeCompositionEnd() {
        InputConnection connection = connect();
        assertTrue(connection.setComposingText("中文", 1, new TextAttribute.Builder().build()));
        assertTrue(input.composing());
        assertTrue(connection.finishComposingText());
        // compositionend is deferred one loop turn, like upstream setTimeout(0).
        assertEquals("", listener.accepted.toString());
        idle();
        assertEquals("中文", listener.accepted.toString());
        assertEquals(SPACER, input.getText().toString());
        idle();
        assertEquals("中文", listener.accepted.toString());
        assertFalse(input.composing());
    }

    @Test public void adjacentCommitAndFinishAreDeduplicated() {
        InputConnection connection = connect();
        connection.setComposingText("你", 1);
        assertTrue(connection.finishComposingText());
        assertTrue(connection.commitText("你", 1));
        idle();
        assertEquals("你", listener.accepted.toString());
        assertEquals(SPACER, input.getText().toString());

        connection.setComposingText("好", 1);
        assertTrue(connection.commitText("好", 1, new TextAttribute.Builder().build()));
        connection.finishComposingText();
        idle();
        assertEquals("你好", listener.accepted.toString());
        assertEquals(SPACER, input.getText().toString());
    }

    @Test public void queuedFinishFlushesBeforeNextComposition() {
        InputConnection connection = connect();
        connection.setComposingText("第一", 1);
        assertTrue(connection.finishComposingText());
        connection.setComposingText("第二", 1);
        assertEquals("第一", listener.accepted.toString());
        assertEquals(SPACER + "第二", input.getText().toString());
        assertTrue(connection.finishComposingText());
        idle();
        assertEquals("第一第二", listener.accepted.toString());
        assertEquals(SPACER, input.getText().toString());
    }

    @Test public void staleAndCancelledSessionsDropFinishedText() {
        InputConnection old = connect();
        old.setComposingText("旧", 1);
        input.arm();
        InputConnection fresh = connect();
        assertFalse(old.commitText("旧", 1));
        assertFalse(old.finishComposingText());
        assertFalse(old.setComposingText("旧", 1));
        assertEquals("", listener.accepted.toString());
        assertEquals(SPACER, input.getText().toString());

        fresh.setComposingText("待丢弃", 1);
        assertTrue(fresh.finishComposingText());
        input.disarm();
        idle();
        assertEquals("", listener.accepted.toString());
        assertFalse(fresh.performEditorAction(EditorInfo.IME_ACTION_DONE));
        assertEquals(0, listener.closes);

        input.arm();
        InputConnection next = connect();
        next.setComposingText("失焦", 1);
        assertTrue(next.finishComposingText());
        input.clearFocus();
        idle();
        assertEquals("", listener.accepted.toString());
        assertTrue(listener.closes >= 1);
        assertEquals(SPACER, input.getText().toString());
    }

    @Test public void deletesDuringCompositionStayLocalAndNeverReachPc() {
        InputConnection connection = connect();
        connection.setComposingText("拼音", 1);
        assertTrue(connection.deleteSurroundingText(1, 0));
        assertTrue(connection.deleteSurroundingTextInCodePoints(1, 0));
        connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
        connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
        assertEquals(0, listener.deletes);
        assertEquals("", listener.accepted.toString());
        assertTrue(input.composing());

        // IME cancel clears the composition without committing or deleting remotely.
        assertTrue(connection.commitText("", 1));
        assertEquals("", listener.accepted.toString());
        assertEquals(SPACER, input.getText().toString());
        assertFalse(input.composing());

        assertTrue(connection.deleteSurroundingText(1, 0));
        connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
        connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
        assertEquals(2, listener.deletes);
        assertEquals("", listener.accepted.toString());
        idle();
        assertEquals("", listener.accepted.toString());
    }

    @Test public void zeroWidthPlaceholderAndEmojiFollowManualScalarRules() {
        assertEquals(SPACER, input.getText().toString());
        InputConnection connection = connect();
        String emoji = "👍🏽";
        assertTrue(connection.commitText(emoji, 1));
        assertEquals(emoji, listener.accepted.toString());
        assertEquals(SPACER, input.getText().toString());

        String family = "家庭👨‍👩‍👧‍👦";
        connection.setComposingText(family, 1);
        assertTrue(connection.finishComposingText());
        idle();
        assertEquals(emoji + family, listener.accepted.toString());
        assertEquals(SPACER, input.getText().toString());

        assertTrue(ManualInput.printable(emoji));
        assertFalse(ManualInput.printable("a\uD83D"));
        assertTrue(ManualInput.accepts(emoji, true));
        assertFalse(ManualInput.accepts(emoji, false));
        assertTrue(ManualInput.accepts("中文1", false));
        assertFalse(ManualInput.accepts("\u0007", true));
        assertFalse(ManualInput.accepts("", true));
        assertFalse(ManualInput.accepts("x".repeat(101), true));
    }

    @Test public void typingBurstKeepsFrameBindingAndDropsOnMismatch() {
        TypingBurst burst = new TypingBurst();
        assertTrue(burst.append("frame-a", "你", 1000));
        assertTrue(burst.matches("frame-a"));
        assertFalse(burst.matches("frame-b"));
        assertEquals("", burst.take("frame-b", 1100));
        assertFalse(burst.active());
        assertTrue(burst.append("frame-a", "👍🏽", 2000));
        assertEquals("👍🏽", burst.take("frame-a", 2100));
        assertEquals("", burst.take("frame-a", 2101));
    }

    @Test public void doneAndEnterOnlyCloseTheLocalEditor() {
        InputConnection connection = connect();
        assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_DONE));
        assertEquals(1, listener.closes);
        assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_GO));
        assertEquals(2, listener.closes);
        assertTrue(connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)));
        assertEquals(3, listener.closes);
        assertEquals("", listener.accepted.toString());
        assertEquals(0, listener.deletes);

        input.disarm();
        assertFalse(connection.performEditorAction(EditorInfo.IME_ACTION_DONE));
        assertEquals(3, listener.closes);
    }
}
