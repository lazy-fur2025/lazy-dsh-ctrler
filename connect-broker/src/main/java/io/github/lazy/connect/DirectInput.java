// Adapted 2026-12-28 from TailRemote web/input-soft-keyboard.js (AGPL-3.0).
package io.github.lazy.connect;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.inputmethod.*;
import android.widget.EditText;

// The IME owns composition (including pinyin). Committed text is read only from
// this focused field and becomes a frame-bound manual request. Like upstream
// compositionend, finishComposingText is flushed on the next main-loop turn so
// an immediately following commitText cannot send the same text twice.
final class DirectInput extends EditText {
    interface Listener {
        boolean accept(String committed);
        void close();
        void localDelete();
    }
    private final Listener listener;
    private static final String SPACER="\u200b";
    private final Handler main=new Handler(Looper.getMainLooper());
    private Runnable pending;
    private void resetField(){setText(SPACER);setSelection(1);}
    boolean composing(){
        CharSequence text=getText();
        if (text==null || text.length()==0) return false;
        return text.length()!=1 || !SPACER.contentEquals(text);
    }
    private String committedText(){
        CharSequence text=getText();
        if (text==null) return "";
        String value=text.toString();
        return value.startsWith(SPACER) ? value.substring(1) : value;
    }
    private void cancelPending(){
        if (pending!=null) {main.removeCallbacks(pending);pending=null;}
    }
    private int epoch;
    private boolean armed;
    DirectInput(Context context,Listener receiver){
        super(context);
        listener=receiver;
        setSingleLine(true);
        setTextSize(14);
        setSaveEnabled(false);
        setFilterTouchesWhenObscured(true);
        setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING |
                EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        setLongClickable(false);
        setOnFocusChangeListener((v,focused)->{
            if (!focused) {
                // Blur cancels composition, including a queued compositionend flush.
                // Invalidate the old epoch and clear the field before notifying the
                // listener, so stale callbacks cannot act and cleanup does not depend
                // on the listener. This also stays safe if close() re-enters.
                cancelPending();
                if (armed) {
                    epoch++;
                    armed=false;
                    resetField();
                    cancelPending();
                    listener.close();
                }
            }
        });
    }
    void arm(){ cancelPending(); epoch++; armed=true; resetField(); }
    void disarm(){ armed=false; epoch++; cancelPending(); setText(""); }
    private boolean current(int token){
        return armed && token==epoch && isAttachedToWindow() && hasFocus() && isShown() && hasWindowFocus();
    }
    @Override public InputConnection onCreateInputConnection(EditorInfo out){
        InputConnection base=super.onCreateInputConnection(out);
        if (base==null) return null;
        int token=epoch;
        return Build.VERSION.SDK_INT>=33 ? new Modern(base,token) : new Connection(base,token);
    }
    private class Connection extends InputConnectionWrapper {
        private final int token;
        Connection(InputConnection target,int token){super(target,false);this.token=token;}
        private boolean current(){ return DirectInput.this.current(token); }
        // End the IME's composing session without committing to the PC yet.
        // The field is reset before the single manual commit; an empty commit
        // (cancel) resets silently.
        private boolean takeField(){
            if (!current()) return false;
            String value=committedText();
            cancelPending();
            if (!super.commitText("",1)) return false;
            resetField();
            return value.isEmpty() || listener.accept(value);
        }
        // A finished composition left the text in the field. Some IMEs follow it
        // with commitText, so the flush waits one loop turn (upstream setTimeout 0).
        private void scheduleFinished(){
            cancelPending();
            pending=()->{
                pending=null;
                if (!current()) {
                    if (armed && token==epoch) resetField();
                    return;
                }
                takeField();
            };
            main.post(pending);
        }
        // A new composition, deletion or commit supersedes a queued finish.
        private void drainPending(){
            if (pending==null) return;
            cancelPending();
            if (current()) takeField();
        }
        @Override public boolean commitText(CharSequence text,int cursor){
            if (!current() || text==null) return false;
            cancelPending();
            String value=text.toString();
            if (value.startsWith(SPACER)) value=value.substring(1);
            if (!super.commitText("",1)) return false;
            resetField();
            return value.isEmpty() || listener.accept(value);
        }
        @Override public boolean finishComposingText(){
            if (!current()) return false;
            if (!super.finishComposingText()) return false;
            if (!current()) return false;
            if (committedText().isEmpty()) {resetField();return true;}
            scheduleFinished();
            return true;
        }
        @Override public boolean setComposingText(CharSequence text,int cursor){
            if (!current()) return false;
            drainPending();
            if (!current()) return false;
            return super.setComposingText(text==null ? "" : text,cursor);
        }
        @Override public boolean setComposingRegion(int start,int end){
            if (!current()) return false;
            return super.setComposingRegion(start,end);
        }
        @Override public boolean deleteSurroundingText(int before,int after){
            if (!current()) return false;
            drainPending();
            if (!current()) return false;
            if (!composing() && before==1 && after==0){listener.localDelete();return true;}
            if (!composing()) return false;
            return super.deleteSurroundingText(before,after);
        }
        @Override public boolean deleteSurroundingTextInCodePoints(int before,int after){
            if (!current()) return false;
            drainPending();
            if (!current()) return false;
            if (!composing() && before==1 && after==0){listener.localDelete();return true;}
            return composing() && super.deleteSurroundingTextInCodePoints(before,after);
        }
        @Override public boolean sendKeyEvent(KeyEvent event){
            if (!current()) return false;
            if (event.getKeyCode()==KeyEvent.KEYCODE_DEL) {
                drainPending();
                if (!current()) return false;
            }
            if (event.getKeyCode()==KeyEvent.KEYCODE_DEL && composing()) return super.sendKeyEvent(event);
            if (event.getAction()!=KeyEvent.ACTION_DOWN) return true;
            if (event.getKeyCode()==KeyEvent.KEYCODE_ENTER) {listener.close();return true;}
            if (event.getKeyCode()==KeyEvent.KEYCODE_DEL) {listener.localDelete();return true;}
            int c=event.getUnicodeChar();
            return c>0 && c<=Character.MAX_VALUE && commitText(String.valueOf((char)c),1);
        }
        @Override public boolean performEditorAction(int action){
            if (!current()) return false;
            // The keyboard's Done/Go/Send key only closes this local editor.
            // It never becomes an Enter key or any other remote key.
            listener.close();
            return true;
        }
    }
    @android.annotation.TargetApi(33)
    private final class Modern extends Connection {
        Modern(InputConnection base,int token){super(base,token);}
        @Override public boolean commitText(CharSequence text,int cursor,TextAttribute attributes){
            return commitText(text,cursor);
        }
        @Override public boolean setComposingText(CharSequence text,int cursor,TextAttribute attributes){
            return setComposingText(text,cursor);
        }
        @Override public boolean setComposingRegion(int start,int end,TextAttribute attributes){
            return setComposingRegion(start,end);
        }
        // The actual SDK only declares the API 34 five-argument replaceText.
        // A replacement range cannot be mapped safely onto the PC, so reject it
        // explicitly and never downgrade it into appended text.
        @android.annotation.TargetApi(34)
        @Override public boolean replaceText(int start,int end,CharSequence text,int cursor,TextAttribute attributes){
            return false;
        }
    }
}
