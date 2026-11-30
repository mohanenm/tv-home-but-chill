package dev.tvhome;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.format.DateFormat;

import java.util.Calendar;

/**
 * Bedtime and break reminders. Nothing here needs the network.
 *
 * Bedtime: an alarm at the chosen time, then a check every 30 minutes for the next six hours.
 * Each check reminds you if the TV is on and not showing art or the screensaver.
 * Break: a check every ~10 minutes adds up how long the screen has been on without a break.
 * Time with the screen off, in the art app, or on the screensaver doesn't count. After the first reminder, it
 * reminds you again every hour.
 *
 * How it reminds you (card, questions, or turning the TV off) is a setting; see Nudge.
 */
public class Reminders extends BroadcastReceiver {

    private static final String PREFS = "reminders";
    private static final String ACTION_BEDTIME = "dev.tvhome.BEDTIME";
    private static final String ACTION_BEDTIME_AGAIN = "dev.tvhome.BEDTIME_AGAIN";
    private static final String ACTION_TICK = "dev.tvhome.TICK";
    // Showing art or the screensaver isn't watching TV.
    private static final String ART_PKG = "com.tcl.exhibit";
    private static final String SCREENSAVER_PKG = "com.google.android.apps.tv.dreamx";

    private static final long MIN = 60 * 1000L;
    private static final long TICK = 10 * MIN;
    private static final long GAP = 25 * MIN;         // a longer silence means the TV was asleep
    private static final long REPEAT = 60 * MIN;
    private static final long BEDTIME_AGAIN = 30 * MIN;
    private static final long BEDTIME_NIGHT = 6 * 60;   // minutes after bedtime that still count as "tonight"

    // ---- settings, called from the home screen ----

    static int bedtime(Context c) { return prefs(c).getInt("bed", -1); }        // minutes after midnight, -1 = off
    static int breakAfter(Context c) { return prefs(c).getInt("break", 0); }    // minutes, 0 = off
    static int mode(Context c) { return prefs(c).getInt("mode", Nudge.CARD); }

    static void save(Context c, int bedMinutes, int breakMinutes, int mode) {
        prefs(c).edit().putInt("bed", bedMinutes).putInt("break", breakMinutes).putInt("mode", mode).apply();
        scheduleBedtime(c);
        scheduleTick(c);
    }

    /** Shows the chosen kind of reminder right now, so you can see what it does. */
    static void test(Context c) {
        Nudge.show(c, "This is a reminder", "It looks like this.", mode(c), false, true);
    }

    /** Safe to call any time; replaces whatever was scheduled. */
    static void schedule(Context c) {
        scheduleBedtime(c);
        scheduleTick(c);
    }

    private static void scheduleBedtime(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent bed = pending(c, ACTION_BEDTIME);
        am.cancel(bed);
        int bedMin = bedtime(c);
        if (bedMin >= 0) {
            Calendar t = Calendar.getInstance();
            t.set(Calendar.HOUR_OF_DAY, bedMin / 60);
            t.set(Calendar.MINUTE, bedMin % 60);
            t.set(Calendar.SECOND, 0);
            t.set(Calendar.MILLISECOND, 0);
            if (t.getTimeInMillis() <= System.currentTimeMillis()) t.add(Calendar.DAY_OF_YEAR, 1);
            // Inexact on purpose: no special permission. Newer Android may deliver it up to ~10 minutes late.
            am.setWindow(AlarmManager.RTC, t.getTimeInMillis(), 10 * MIN, bed);
        }
    }

    private static void scheduleTick(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent tick = pending(c, ACTION_TICK);
        am.cancel(tick);
        if (breakAfter(c) > 0) {
            am.setWindow(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + TICK, 5 * MIN, tick);
        }
    }

    // ---- alarms ----

    @Override
    public void onReceive(Context context, Intent intent) {
        Context c = context.getApplicationContext();
        String action = intent.getAction();
        if (ACTION_BEDTIME.equals(action)) {
            scheduleBedtime(c); // tomorrow, first, so an error below can't break the chain
            bedtimeCheck(c);
        } else if (ACTION_BEDTIME_AGAIN.equals(action)) {
            bedtimeCheck(c);
        } else if (ACTION_TICK.equals(action)) {
            scheduleTick(c);
            tick(c);
        }
    }

    /**
     * From bedtime until six hours after, check every 30 minutes. Remind only if the TV is on
     * and showing something other than art or the screensaver.
     */
    private static void bedtimeCheck(Context c) {
        int m = bedtime(c);
        if (minutesPast(m) >= BEDTIME_NIGHT) return; // the night is over (or the alarm came very late); stop
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            am.setWindow(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + BEDTIME_AGAIN, 5 * MIN,
                    pending(c, ACTION_BEDTIME_AGAIN));
        }
        if (!screenOn(c) || idleInFront(c)) return;
        Calendar t = Calendar.getInstance();
        t.set(Calendar.HOUR_OF_DAY, m / 60);
        t.set(Calendar.MINUTE, m % 60);
        String at = DateFormat.getTimeFormat(c).format(t.getTime());
        Nudge.show(c, "It's past " + at, "That's your bedtime.", mode(c), true, false);
    }

    private static boolean idleInFront(Context c) {
        long now = System.currentTimeMillis();
        String front = latestForeground(c, now - 12 * 60 * MIN, now);
        return ART_PKG.equals(front) || SCREENSAVER_PKG.equals(front);
    }

    /** Minutes since today's (or last night's) bedtime. */
    private static long minutesPast(int bedMin) {
        if (bedMin < 0) return Long.MAX_VALUE;
        Calendar now = Calendar.getInstance();
        long nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        return ((nowMin - bedMin) % 1440 + 1440) % 1440;
    }

    private static void tick(Context c) {
        SharedPreferences p = prefs(c);
        long now = SystemClock.elapsedRealtime();
        long last = p.getLong("lastTick", 0);
        long since = p.getLong("onSince", now);
        long nudged = p.getLong("nudged", 0);
        long wall = System.currentTimeMillis();

        // The art app counts as a break. Remember what was in front last time, and only look at new events.
        String front = p.getString("front", null);
        String latest = latestForeground(c, Math.max(p.getLong("lastWall", 0), wall - 30 * MIN), wall);
        if (latest != null) front = latest;

        // elapsedRealtime restarts at boot, so values from before a reboot are meaningless.
        long boot = wall - now;
        boolean rebooted = Math.abs(boot - p.getLong("boot", boot)) > MIN || now < last || now < since;
        boolean idle = ART_PKG.equals(front) || SCREENSAVER_PKG.equals(front);
        boolean counting = !rebooted && screenOn(c) && last > 0 && now - last < GAP && !idle;
        if (!counting) {
            since = now;
            nudged = 0;
        } else {
            long on = now - since;
            if (on >= breakAfter(c) * MIN && (nudged == 0 || now - nudged >= REPEAT)) {
                Nudge.show(c, "Time for a break?", "The TV has been on for " + hours(on) + ".", mode(c), false, false);
                nudged = now;
            }
        }
        p.edit().putLong("lastTick", now).putLong("onSince", since).putLong("nudged", nudged)
                .putLong("lastWall", wall).putLong("boot", boot).putString("front", front).apply();
    }

    private static String hours(long ms) {
        long h = ms / (60 * MIN);
        long m = (ms / MIN) % 60;
        if (h == 0) return m + " minutes";
        String hs = h == 1 ? "1 hour" : h + " hours";
        return m < 10 ? hs : hs + " " + m + " minutes";
    }

    private static boolean screenOn(Context c) {
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isInteractive();
    }

    /** Last app brought to the front between two times, or null if none (or no usage access). */
    private static String latestForeground(Context c, long from, long to) {
        try {
            UsageStatsManager usm = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return null;
            UsageEvents events = usm.queryEvents(from, to);
            UsageEvents.Event e = new UsageEvents.Event();
            String top = null;
            while (events.hasNextEvent()) {
                events.getNextEvent(e);
                if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) top = e.getPackageName();
            }
            return top;
        } catch (Exception e) {
            return null;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static PendingIntent pending(Context c, String action) {
        Intent i = new Intent(c, Reminders.class).setAction(action);
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
