package com.nasposter.tv;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

/**
 * Text field for the remote, with two stages (works from Android 4.4):
 *
 * <ol>
 *   <li><b>Browse</b> (default): D-pad focus only shows the focus ring; no cursor, no keyboard, and ▲ ▼ ◀ ▶ move on
 *   to the next control instead of the text cursor.</li>
 *   <li><b>Edit</b>: OK / Enter starts editing (cursor and on-screen keyboard, accent border).</li>
 * </ol>
 *
 * Back (also while the keyboard is up), the keyboard's Done / Next / Search key or leaving the field commits: editing
 * ends, the {@link OnCommitListener} runs (the screen's save for that value) and focus stays on the field in browse
 * state. Text from the phone remote ({@code Input.SendText}) goes into whichever TvEditText has focus, in either stage.
 */
public class TvEditText extends EditText {

    public interface OnCommitListener {
        /** The user (or the phone) finished editing; persist {@code text} the way the screen's Save would. */
        void onCommit(TvEditText field, String text);
    }

    private static WeakReference<TvEditText> focused = new WeakReference<>(null);

    private boolean editing;
    private OnCommitListener commitListener;

    public TvEditText(Context c) { super(c); init(); }

    public TvEditText(Context c, AttributeSet a) { super(c, a); init(); }

    public TvEditText(Context c, AttributeSet a, int s) { super(c, a, s); init(); }

    private void init() {
        setCursorVisible(false);
        noKeyboardOnFocus();
    }

    /** No keyboard just because the field got D-pad focus (setShowSoftInputOnFocus is public from API 21). */
    private void noKeyboardOnFocus() {
        if (Build.VERSION.SDK_INT >= 21) {
            setShowSoftInputOnFocus(false);
            return;
        }
        try {
            Method m = EditText.class.getMethod("setSoftInputShownOnFocus", boolean.class);
            m.invoke(this, false);
        } catch (Throwable ignored) {
            // Older platforms without the hidden method: focus alone never opened the keyboard on TV builds anyway.
        }
    }

    public void setOnCommitListener(OnCommitListener l) { commitListener = l; }

    public boolean isEditing() { return editing; }

    /** The TvEditText that currently has focus, or null. Main thread only. */
    public static TvEditText focusedField() {
        TvEditText f = focused.get();
        return f != null && f.hasFocus() && f.isShown() ? f : null;
    }

    // ------------------------------------------------------------------ stages

    public void startEditing() {
        if (editing) return;
        editing = true;
        setActivated(true);
        setCursorVisible(true);
        setSelection(length());
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
    }

    /** Ends editing (if active), hides the keyboard and runs the commit listener. */
    public void commit() {
        editing = false;
        setActivated(false);
        setCursorVisible(false);
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        if (commitListener != null) commitListener.onCommit(this, getText().toString());
    }

    /** Writes text from the phone remote and commits it. Returns true when the field saves on commit. */
    public boolean fillFromRemote(String text) {
        setText(text);
        setSelection(length());
        commit();
        if (!hasFocus()) requestFocus();
        return commitListener != null;
    }

    // ------------------------------------------------------------------ keys

    private static boolean isOk(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    private static boolean isArrow(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (!editing) {
            // Not consumed: the window moves focus to the neighbouring control.
            if (isArrow(keyCode)) return false;
            if (isOk(keyCode)) return true;            // handled on key-up
        } else if (keyCode == KeyEvent.KEYCODE_BACK) {
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (!editing && isOk(keyCode)) {
            startEditing();
            return true;
        }
        if (editing && keyCode == KeyEvent.KEYCODE_BACK) {
            commit();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    /** Back while the keyboard is up: commit at once (one press), instead of only closing the keyboard. */
    @Override public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        if (editing && keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP) commit();
            return true;
        }
        return super.onKeyPreIme(keyCode, event);
    }

    @Override public void onEditorAction(int actionCode) {
        if (editing && (actionCode == EditorInfo.IME_ACTION_DONE || actionCode == EditorInfo.IME_ACTION_NEXT
                || actionCode == EditorInfo.IME_ACTION_GO || actionCode == EditorInfo.IME_ACTION_SEARCH)) {
            commit();
        }
        super.onEditorAction(actionCode);
    }

    @Override public boolean performClick() {
        // Touch or mouse click on boxes that have them: start editing.
        startEditing();
        return super.performClick();
    }

    @Override protected void onFocusChanged(boolean gained, int direction, Rect previous) {
        super.onFocusChanged(gained, direction, previous);
        if (gained) {
            focused = new WeakReference<>(this);
        } else {
            if (focused.get() == this) focused = new WeakReference<>(null);
            if (editing) commit();
        }
    }
}
