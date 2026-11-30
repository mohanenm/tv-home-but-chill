package dev.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;

/**
 * Some Google TV builds won't let another app be the default Home. This sends you here
 * whenever the Google TV home screen comes up instead. It only gets window-change events
 * from that one package (see res/xml/home_watcher.xml) and doesn't read screen content.
 *
 * It's also how a reminder can put the TV to sleep.
 */
public class HomeWatcher extends AccessibilityService {

    // The Google TV home screen itself. Other launcherx windows (search, profiles) are left alone.
    private static final String GOOGLE_HOME = "com.google.android.apps.tv.launcherx.home.HomeActivity";

    private static HomeWatcher running;
    private long last = 0;

    static boolean canSleep() {
        return running != null && Build.VERSION.SDK_INT >= 28;
    }

    static void sleep() {
        if (canSleep()) running.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    @Override
    protected void onServiceConnected() {
        running = this;
        Reminders.schedule(this); // alarms don't survive a reboot
        // Right after boot the Google home screen may already be up before we were connected.
        if (SystemClock.elapsedRealtime() < 2 * 60 * 1000L) goHome();
    }

    @Override
    public void onDestroy() {
        if (running == this) running = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        if (event.getClassName() == null || !GOOGLE_HOME.contentEquals(event.getClassName())) return;
        long now = SystemClock.elapsedRealtime();
        if (now - last < 300) return;
        last = now;
        goHome();
    }

    private void goHome() {
        Intent i = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onInterrupt() {
    }
}
