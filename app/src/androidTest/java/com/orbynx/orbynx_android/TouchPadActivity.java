package com.orbynx.orbynx_android;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;

/**
 * Another app, for the tests: writes down how it is touched, and has a text
 * field. In Java, for the same reason as {@link FakeChatApp}.
 */
public class TouchPadActivity extends Activity {
    static final String TAG = "TouchPad";
    private VelocityTracker velocity;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        View pad = new View(this);
        pad.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) velocity = VelocityTracker.obtain();
            velocity.addMovement(event);
            velocity.computeCurrentVelocity(1000);
            String name = MotionEvent.actionToString(action).replace("ACTION_", "");
            Log.i(TAG, name + " " + Math.round(event.getRawX()) + " " + Math.round(event.getRawY())
                    + " " + (event.getEventTime() - event.getDownTime()) + " " + Math.round(velocity.getYVelocity()));
            return false;
        });
        pad.setOnClickListener(view -> Log.i(TAG, "CLICK"));
        pad.setOnLongClickListener(view -> {
            Log.i(TAG, "LONG");
            return true;
        });
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        field.setOnEditorActionListener((view, action, event) -> {
            Log.i(TAG, "FIELD " + action + " [" + view.getText() + "]");
            return true;
        });
        FrameLayout page = new FrameLayout(this);
        page.addView(pad, new FrameLayout.LayoutParams(-1, -1));
        page.addView(field, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(0, insets.getInsets(WindowInsets.Type.systemBars()).top, 0, 0);
            return insets;
        });
        field.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> view.post(() -> {
            int[] place = new int[2];
            view.getLocationOnScreen(place);
            Log.i(TAG, "AT " + (place[0] + view.getWidth() / 2) + " " + (place[1] + view.getHeight() / 2));
        }));
        setContentView(page);
    }
}
