package id.iingstd.remote;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.graphics.Path;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

final public class RemoteInput extends AccessibilityService {
    static volatile RemoteInput instance;
    private long lastInput;
    private boolean gestureRunning;

    @Override protected void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}
    @Override public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    void accept(ShareService session, int geometry, String command) {
        if (instance != this || !session.allowsInput(geometry)
                || getSystemService(KeyguardManager.class).isKeyguardLocked()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastInput < 80) return;
        lastInput = now;
        if (command.equals("HOME")) {
            performGlobalAction(GLOBAL_ACTION_HOME);
            return;
        }
        if (command.equals("BACK")) {
            performGlobalAction(GLOBAL_ACTION_BACK);
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        try {
            CharSequence pkg = root.getPackageName();
            if (pkg == null || getPackageName().contentEquals(pkg)
                    || pkg.toString().contains("permissioncontroller")
                    || pkg.toString().contains("packageinstaller")) return;
            if (command.startsWith("TEXT ")) {
                insertText(root, command.substring(5));
                return;
            }
            Wire.Gesture gesture = Wire.gesture(command);
            if (gesture == null || gestureRunning) return;
            int[] dimensions = new int[2];
            session.displaySize(dimensions);
            float width = Math.max(0, dimensions[0] - 1), height = Math.max(0, dimensions[1] - 1);
            if (width == 0 || height == 0) return;
            Path path = new Path();
            path.moveTo(gesture.x1 * width, gesture.y1 * height);
            path.lineTo(gesture.x2 * width, gesture.y2 * height);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, gesture.ms);
            gestureRunning = dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(),
                    new GestureResultCallback() {
                        @Override public void onCompleted(GestureDescription description) { gestureRunning = false; }
                        @Override public void onCancelled(GestureDescription description) { gestureRunning = false; }
                    }, null);
        } finally { root.recycle(); }
    }

    private void insertText(AccessibilityNodeInfo root, String input) {
        if (input.isEmpty() || input.length() > 1000) return;
        AccessibilityNodeInfo field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (field == null) return;
        try {
            if (!field.isEditable() || field.isPassword()) return;
            CharSequence old = field.isShowingHintText() ? "" : field.getText();
            if (old == null) old = "";
            if (old.length() > 12_000) return;
            int from = field.getTextSelectionStart(), to = field.getTextSelectionEnd();
            if (from < 0 || to < 0) from = to = old.length();
            int start = Math.min(Math.min(from, to), old.length());
            int end = Math.min(Math.max(from, to), old.length());
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    old.subSequence(0, start).toString() + input + old.subSequence(end, old.length()));
            if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                Bundle selection = new Bundle();
                selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start + input.length());
                selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + input.length());
                field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection);
            }
        } finally { field.recycle(); }
    }
}
