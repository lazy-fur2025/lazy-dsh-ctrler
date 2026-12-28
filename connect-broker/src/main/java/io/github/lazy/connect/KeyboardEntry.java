package io.github.lazy.connect;

import android.graphics.Rect;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import java.util.function.BooleanSupplier;

// A phone-side editor only. Revealing or dismissing the IME never sends a key.
final class KeyboardEntry {
    private final EditText field;
    private final View submit;
    private final BooleanSupplier allowed;
    private final Runnable reveal=this::reveal;
    private final Runnable scroll=this::scroll;

    KeyboardEntry(EditText field, View submit, BooleanSupplier allowed) {
        this.field=field; this.submit=submit; this.allowed=allowed;
        field.setFocusableInTouchMode(true);
        field.setShowSoftInputOnFocus(true);
        field.setOnEditorActionListener((v,action,event)->{
            if (action!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            dismiss();
            return true;
        });
    }
    boolean open(){
        if (!allowed.getAsBoolean() || !field.isShown() || !field.isEnabled() ||
                !field.isAttachedToWindow() || !field.requestFocus()) return false;
        field.setSelection(field.length());
        field.removeCallbacks(reveal);
        field.post(reveal);
        return true;
    }
    private void reveal(){
        if (!allowed.getAsBoolean() || !field.hasFocus() || !field.isShown() ||
                !field.isAttachedToWindow() || !field.hasWindowFocus()) return;
        InputMethodManager imm=field.getContext().getSystemService(InputMethodManager.class);
        if (imm!=null) imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
        if (Build.VERSION.SDK_INT>=30) {
            WindowInsetsController c=field.getWindowInsetsController();
            if (c!=null) c.show(WindowInsets.Type.ime());
        }
        field.removeCallbacks(scroll);
        field.postDelayed(scroll,320);
    }
    private void scroll(){
        if (allowed.getAsBoolean() && field.hasFocus() && field.isShown()) {
            int bottom=submit.getParent()==field.getParent()
                    ? Math.max(field.getHeight(),submit.getBottom()-field.getTop()) : field.getHeight();
            field.requestRectangleOnScreen(new Rect(0,0,field.getWidth(),bottom),true);
        }
    }
    void dismiss(){
        field.removeCallbacks(reveal);
        field.removeCallbacks(scroll);
        if (!field.hasFocus()) return;
        InputMethodManager imm=field.getContext().getSystemService(InputMethodManager.class);
        if (imm!=null && field.getWindowToken()!=null) imm.hideSoftInputFromWindow(field.getWindowToken(),0);
        field.clearFocus();
    }
}
