package id.iingstd.remote;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;

public final class RemoteInput extends AccessibilityService {
    static volatile RemoteInput instance;
    private long lastInput;
    private boolean gestureRunning;
    private boolean restrictedWindow = true;

    @Override protected void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        ShareService session = ShareService.current;
        if (session == null || !session.isStreaming()) {
            restrictedWindow = true;
            return;
        }
        CharSequence name = event.getPackageName();
        if (name == null) {
            restrictedWindow = true;
            return;
        }
        String pkg = name.toString();
        restrictedWindow = getPackageName().equals(pkg) || "com.android.settings".equals(pkg)
                || "com.android.systemui".equals(pkg) || pkg.contains("permissioncontroller")
                || pkg.contains("packageinstaller");
    }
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
        if (restrictedWindow) return;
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
    }
}
