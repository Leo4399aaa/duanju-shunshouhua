package com.duanju.autoscroll;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Event-driven engine: the system wakes us only when the screen changes.
 *
 * Recognition rules are taken from public 红果短剧 rules:
 *  - GKD rule: [text="广告"] -> swipe up (0.7h -> 0.3h, 300ms)
 *  - GKD rule: [text*="s后可继续"] -> wait for the countdown, then swipe
 *  - "红果轻滑": short hint "上滑继续观看" -> swipe now;
 *    long hint "X秒后可继续上滑" -> wait, swipe, retry once ~5.5s later.
 */
public class AutoScrollService extends AccessibilityService {

    private static final long DEBOUNCE_MS = 800;
    private static final long MIN_INTERVAL_MS = 1200;
    private static final int MAX_NODES = 400;
    private static final int MAX_SWIPES_PER_SCREEN = 2;
    private static final long SWIPE_WINDOW_MS = 10000;

    private static final long FIRST_WAIT_MS = 4500;
    private static final long RETRY_WAIT_MS = 5500;
    private static final int MAX_WAIT_SWIPES = 2;
    private static final long WAIT_COOLDOWN_MS = 60000;

    /** Buttons we actively click. */
    private static final String[] CLICK_WORDS = {
            "跳过", "关闭广告", "下一集", "继续观看", "关闭片尾"
    };

    /** "9s后可继续上滑" / "9 秒后可继续上滑观看短剧" */
    private static final Pattern COUNTDOWN = Pattern.compile("(\\d{1,2})(s|秒)后");

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable scanTask = new Runnable() {
        @Override
        public void run() {
            scan();
        }
    };
    private final Runnable waitAttemptTask = new Runnable() {
        @Override
        public void run() {
            onWaitAttempt();
        }
    };

    private long lastActionAt = 0L;
    private String lastSignature = "";
    private int lastSignatureCount = 0;
    private long lastSignatureAt = 0L;

    private boolean waitActive = false;
    private String waitPkg = "";
    private int waitSwipes = 0;
    private String waitCooldownSignature = "";
    private long waitCooldownAt = 0L;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 100;
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            setServiceInfo(info);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null) return;
        if (!Prefs.isEnabled(this) || !Prefs.isAllowed(this, pkg.toString())) return;

        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            return;
        }
        handler.removeCallbacks(scanTask);
        handler.postDelayed(scanTask, DEBOUNCE_MS);
    }

    @Override
    public void onInterrupt() {
        cancelAll();
    }

    @Override
    public void onDestroy() {
        cancelAll();
        super.onDestroy();
    }

    private void cancelAll() {
        handler.removeCallbacks(scanTask);
        resetWait();
    }

    private void scan() {
        if (!Prefs.isEnabled(this)) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        CharSequence pkgCs = root.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        if (!Prefs.isAllowed(this, pkg)) return;

        List<AccessibilityNodeInfo> nodes = collectVisibleNodes(root);
        if (nodes.isEmpty()) return;

        long now = System.currentTimeMillis();
        if (now - lastActionAt < MIN_INTERVAL_MS) return;

        // 1) A visible skip / next-episode button wins: click it.
        for (AccessibilityNodeInfo n : nodes) {
            if (!matchesAny(n, CLICK_WORDS)) continue;
            if (performClick(n)) {
                markAction();
                return;
            }
        }

        StringBuilder allBuilder = new StringBuilder();
        for (AccessibilityNodeInfo n : nodes) {
            String t = textOf(n);
            if (!t.isEmpty()) allBuilder.append(t).append('|');
        }
        String all = allBuilder.toString();

        // 2) Countdown ad: "9s后可继续上滑" -> wait for it, then swipe.
        if (isCountdownAd(all)) {
            if (waitActive) return;
            String cooldown = pkg + "#wait";
            if (cooldown.equals(waitCooldownSignature)
                    && now - waitCooldownAt < WAIT_COOLDOWN_MS) {
                return;
            }
            waitActive = true;
            waitPkg = pkg;
            waitSwipes = 0;
            handler.postDelayed(waitAttemptTask, computeWaitMs(nodes));
            return;
        }

        // 3) Directly swipable ad: "广告" tag or "上滑继续观看" hint.
        if (!hasExactText(nodes, "广告")
                && !all.contains("上滑继续")
                && !all.contains("跳过")) {
            return;
        }

        String signature = pkg + '#' + all;
        if (signature.equals(lastSignature) && now - lastSignatureAt < SWIPE_WINDOW_MS) {
            if (lastSignatureCount >= MAX_SWIPES_PER_SCREEN) return;
        } else {
            lastSignature = signature;
            lastSignatureCount = 0;
        }
        if (swipeUp()) {
            lastSignatureCount++;
            lastSignatureAt = now;
            markAction();
        }
    }

    /** One swipe attempt of the countdown flow; re-checks the screen each time. */
    private void onWaitAttempt() {
        if (!waitActive) return;
        if (!Prefs.isEnabled(this)) {
            resetWait();
            return;
        }

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            resetWait();
            return;
        }
        CharSequence pkgCs = root.getPackageName();
        if (pkgCs == null) {
            resetWait();
            return;
        }
        String pkg = pkgCs.toString();
        if (!Prefs.isAllowed(this, pkg) || !pkg.equals(waitPkg)) {
            resetWait();
            return;
        }

        List<AccessibilityNodeInfo> nodes = collectVisibleNodes(root);
        if (!stillAdPage(nodes)) {
            resetWait();
            return;
        }

        if (waitSwipes >= MAX_WAIT_SWIPES) {
            waitCooldownSignature = waitPkg + "#wait";
            waitCooldownAt = System.currentTimeMillis();
            resetWait();
            return;
        }

        if (swipeUp()) {
            waitSwipes++;
            markAction();
        }
        handler.postDelayed(waitAttemptTask, RETRY_WAIT_MS);
    }

    private boolean stillAdPage(List<AccessibilityNodeInfo> nodes) {
        StringBuilder allBuilder = new StringBuilder();
        for (AccessibilityNodeInfo n : nodes) {
            String t = textOf(n);
            if (!t.isEmpty()) allBuilder.append(t).append('|');
        }
        String all = allBuilder.toString();
        return isCountdownAd(all)
                || hasExactText(nodes, "广告")
                || all.contains("上滑继续")
                || all.contains("跳过");
    }

    private boolean isCountdownAd(String all) {
        return all.contains("s后可继续") || all.contains("秒后可继续");
    }

    private long computeWaitMs(List<AccessibilityNodeInfo> nodes) {
        for (AccessibilityNodeInfo n : nodes) {
            Matcher matcher = COUNTDOWN.matcher(textOf(n));
            if (!matcher.find()) continue;
            try {
                int seconds = Integer.parseInt(matcher.group(1));
                long ms = seconds * 1000L + 800L;
                return Math.max(FIRST_WAIT_MS, Math.min(ms, 20000L));
            } catch (NumberFormatException ignored) {
                // fall through to the default wait
            }
        }
        return FIRST_WAIT_MS;
    }

    private void resetWait() {
        waitActive = false;
        waitPkg = "";
        waitSwipes = 0;
        handler.removeCallbacks(waitAttemptTask);
    }

    private List<AccessibilityNodeInfo> collectVisibleNodes(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited < MAX_NODES) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            if (n == null || !n.isVisibleToUser()) continue;
            nodes.add(n);
            int count = n.getChildCount();
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo child = n.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return nodes;
    }

    private boolean hasExactText(List<AccessibilityNodeInfo> nodes, String expected) {
        for (AccessibilityNodeInfo n : nodes) {
            if (textOf(n).equals(expected)) return true;
        }
        return false;
    }

    private boolean matchesAny(AccessibilityNodeInfo node, String[] words) {
        String text = textOf(node);
        if (text.isEmpty()) return false;
        for (String word : words) {
            if (text.contains(word)) return true;
        }
        return false;
    }

    private String textOf(AccessibilityNodeInfo node) {
        StringBuilder sb = new StringBuilder();
        if (node.getText() != null) sb.append(node.getText());
        if (node.getContentDescription() != null) {
            sb.append(' ').append(node.getContentDescription());
        }
        return sb.toString().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    /** Click the node, or its nearest clickable ancestor; fall back to a physical tap. */
    private boolean performClick(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        for (int i = 0; i < 6 && current != null; i++) {
            if (current.isClickable()
                    && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
            current = current.getParent();
        }
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (bounds.width() <= 0 || bounds.height() <= 0) return false;
        return tap(bounds.exactCenterX(), bounds.exactCenterY());
    }

    private boolean tap(float x, float y) {
        Path path = new Path();
        path.moveTo(x, y);
        return dispatchPath(path, 60);
    }

    private boolean swipeUp() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float x = dm.widthPixels / 2f;
        float fromY = dm.heightPixels * 0.70f;
        float toY = dm.heightPixels * 0.30f;
        Path path = new Path();
        path.moveTo(x, fromY);
        path.lineTo(x, toY);
        return dispatchPath(path, 300);
    }

    private boolean dispatchPath(Path path, long durationMs) {
        long duration = Math.max(1L, Math.min(durationMs, GestureDescription.getMaxGestureDuration()));
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, duration);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke)
                .build();
        return dispatchGesture(gesture, null, null);
    }

    private void markAction() {
        lastActionAt = System.currentTimeMillis();
        Prefs.bumpActionCount(this);
    }
}
