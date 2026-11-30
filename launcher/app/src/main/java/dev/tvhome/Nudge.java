package dev.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * What a reminder looks like on screen, drawn over whatever app is open.
 *
 *   CARD     small card in the corner, gone after 12 seconds
 *   PUZZLE   full screen; pauses playback; two quick sums, then two honest yes/no check-ins
 *   SLEEP    full screen; 60-second countdown, then the TV goes to sleep unless you press select
 *
 * Back on the questions skips to the last screen (stop, or keep watching anyway).
 */
final class Nudge {

    static final int CARD = 0, PUZZLE = 1, SLEEP = 2;

    private static final int BG = 0xFF0E1012, SURFACE = 0xFF24292E, TEXT = 0xFFF2F3F0, TEXT2 = 0xFFAEB3B6;
    private static View showing;   // one at a time
    private static BroadcastReceiver screenOff;

    static boolean canShow(Context c) { return Settings.canDrawOverlays(c); }

    // Check-in questions and the answer that means "fine, carry on".
    private static final String[][] BEDTIME_CHECKS = {
            {"Should you be asleep right now?", "No"},
            {"Do you have to be up early tomorrow?", "No"},
            {"Will you be glad you stayed up?", "Yes"},
    };
    private static final String[][] BREAK_CHECKS = {
            {"Is the kitchen clean?", "Yes"},
            {"Have you moved in the last hour?", "Yes"},
            {"Have you had some water lately?", "Yes"},
            {"Is there something you meant to get done today?", "No"},
    };

    /** test: shown from "Try it now", so Back closes it. */
    static void show(final Context c, String title, String body, int mode, boolean bedtime, boolean test) {
        if (!canShow(c) || showing != null) return;
        if (mode == SLEEP && !HomeWatcher.canSleep()) mode = PUZZLE; // can't turn the TV off without the helper
        Ui ui = new Ui(c);
        if (mode == CARD) ui.card(title, body);
        else if (mode == PUZZLE) ui.puzzle(title, body, bedtime, test);
        else ui.countdown(title, test);
    }

    private static final class Ui {
        final Context c;
        final WindowManager wm;
        final float px;          // layout is in 1080p units, like the home screen
        final Handler main = new Handler(Looper.getMainLooper());
        View mine;               // this reminder's window, so a late timer can't remove a newer one
        boolean sawDown;         // ignore a key-up whose key-down happened before we appeared
        boolean wasPlaying;

        Ui(Context c) {
            this.c = c;
            wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            DisplayMetrics dm = c.getResources().getDisplayMetrics();
            px = Math.min(dm.widthPixels / 1920f, dm.heightPixels / 1080f);
        }

        // ---- card ----

        void card(String title, String body) {
            LinearLayout box = column();
            box.setPadding(n(40), n(30), n(40), n(32));
            box.setBackground(rounded(0xF01B1F23, 24));
            TextView t = text(title, 38, TEXT, 600);
            t.setGravity(Gravity.START);
            box.addView(t, fill());
            TextView b = text(body, 29, TEXT2, 400);
            b.setGravity(Gravity.START);
            b.setPadding(0, n(6), 0, 0);
            box.addView(b, fill());

            // Fixed size, so the text wraps inside it instead of the window measuring it short.
            WindowManager.LayoutParams lp = params(false);
            lp.width = n(720);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.BOTTOM | Gravity.END;
            lp.x = n(80);   // tvOS safe area: 80 from the sides, 60 from the bottom
            lp.y = n(60);
            if (!add(box, lp)) return;
            main.postDelayed(new Runnable() { public void run() { remove(); } }, 12000);
        }

        // ---- questions: two sums, then two honest check-ins ----

        void puzzle(String title, String body, final boolean bedtime, final boolean test) {
            pause();
            final LinearLayout col = fullScreenColumn(title, body + " Answer a few questions to keep watching.");
            final TextView question = text("", 64, TEXT, 700);
            question.setPadding(0, n(56), 0, n(40));
            col.addView(question, fill());
            final LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER);
            row.setClipChildren(false);   // the focused answer grows a little; don't cut its edges
            row.setPadding(0, n(12), 0, n(12));
            col.addView(row, fill());
            final TextView feedback = text(" ", 29, TEXT2, 400);
            feedback.setPadding(0, n(36), 0, 0);
            col.addView(feedback, fill());

            final Random r = new Random();
            final List<String[]> checks = pick(bedtime ? BEDTIME_CHECKS : BREAK_CHECKS, 2, r);
            final List<String> options = new ArrayList<>();
            // step: 0-1 sums, 2-3 check-ins, 4 "call it here?" ; [step, focused, answer, stop]
            final int[] st = {0, 0, 0, 0};

            final Runnable show = new Runnable() {
                public void run() {
                    options.clear();
                    st[1] = 0;
                    if (st[0] < 2) {
                        int a = 12 + r.nextInt(37), b = 11 + r.nextInt(37);
                        st[2] = a + b;
                        List<Integer> nums = new ArrayList<>();
                        nums.add(st[2]);
                        while (nums.size() < 4) {
                            int wrong = st[2] + (r.nextBoolean() ? 1 : -1) * (1 + r.nextInt(10));
                            if (!nums.contains(wrong)) nums.add(wrong);
                        }
                        Collections.shuffle(nums, r);
                        for (int x : nums) options.add(String.valueOf(x));
                        question.setText(a + " + " + b);
                    } else if (st[0] < 4) {
                        question.setText(checks.get(st[0] - 2)[0]);
                        options.add("Yes");
                        options.add("No");
                    } else {
                        question.setText(bedtime ? "Maybe call it a night." : "Maybe take that break.");
                        options.add(HomeWatcher.canSleep() ? "Turn off the TV" : "Stop for now");
                        options.add("Keep watching");
                    }
                    paintOptions(row, options, st[1]);
                }
            };
            show.run();

            View root = wrap(col);
            root.setOnKeyListener(new View.OnKeyListener() {
                public boolean onKey(View v, int key, KeyEvent e) {
                    if (isPassThrough(key)) return false;
                    if (e.getAction() == KeyEvent.ACTION_DOWN) { sawDown = true; return true; }
                    if (!sawDown) return true;
                    if (key == KeyEvent.KEYCODE_BACK) {
                        // Back skips ahead to the choice: stop, or keep watching anyway.
                        if (test) { remove(); return true; }
                        st[0] = 4;
                        show.run();
                        return true;
                    }
                    if (key == KeyEvent.KEYCODE_DPAD_LEFT) st[1] = Math.max(0, st[1] - 1);
                    else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) st[1] = Math.min(options.size() - 1, st[1] + 1);
                    else if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) {
                        String picked = options.get(st[1]);
                        feedback.setText(" ");
                        if (st[0] < 2) {
                            if (!picked.equals(String.valueOf(st[2]))) {
                                feedback.setText("Not quite. Here's another one.");
                                show.run();
                                return true;
                            }
                        } else if (st[0] < 4) {
                            if (!picked.equals(checks.get(st[0] - 2)[1])) st[3] = 1;
                        } else {
                            remove();
                            if (picked.equals("Keep watching")) resume();
                            else HomeWatcher.sleep(); // does nothing without the helper; playback stays paused
                            return true;
                        }
                        st[0]++;
                        if (st[0] == 4 && st[3] == 0) {   // honest answers say carry on
                            remove();
                            resume();
                            return true;
                        }
                        show.run();
                        return true;
                    }
                    paintOptions(row, options, st[1]);
                    return true;
                }
            });
            add(root, params(true));
        }

        void paintOptions(LinearLayout row, List<String> options, int focused) {
            row.removeAllViews();
            boolean words = options.get(0).length() > 4;
            for (int i = 0; i < options.size(); i++) {
                TextView o = text(options.get(i), words ? 31 : 48, i == focused ? BG : TEXT, words ? 600 : 700);
                o.setGravity(Gravity.CENTER);
                o.setBackground(rounded(i == focused ? TEXT : SURFACE, 20));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(n(words ? 360 : 220), n(words ? 96 : 120));
                lp.setMargins(n(20), 0, n(20), 0);
                o.setScaleX(i == focused ? 1.08f : 1f);
                o.setScaleY(i == focused ? 1.08f : 1f);
                row.addView(o, lp);
            }
        }

        // ---- countdown to sleep ----

        void countdown(String title, final boolean test) {
            final LinearLayout col = fullScreenColumn(title, "The TV will turn off. Press select to keep watching.");
            final TextView count = text("60", 120, TEXT, 700);
            count.setPadding(0, n(48), 0, n(48));
            col.addView(count, fill());
            TextView keep = text("Keep watching", 31, BG, 600);
            keep.setGravity(Gravity.CENTER);
            keep.setBackground(rounded(TEXT, 18));
            LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(n(460), n(84));
            kp.gravity = Gravity.CENTER_HORIZONTAL;
            col.addView(keep, kp);

            final int[] left = {60};
            final Runnable tick = new Runnable() {
                public void run() {
                    if (showing != mine) return;
                    left[0]--;
                    if (left[0] <= 0) {
                        remove();
                        HomeWatcher.sleep();
                        return;
                    }
                    count.setText(String.valueOf(left[0]));
                    main.postDelayed(this, 1000);
                }
            };
            View root = wrap(col);
            root.setOnKeyListener(new View.OnKeyListener() {
                public boolean onKey(View v, int key, KeyEvent e) {
                    if (isPassThrough(key)) return false;
                    if (e.getAction() == KeyEvent.ACTION_DOWN) { sawDown = true; return true; }
                    if (sawDown && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                            || (test && key == KeyEvent.KEYCODE_BACK))) {
                        remove();
                    }
                    return true;
                }
            });
            if (add(root, params(true))) main.postDelayed(tick, 1000);
        }

        // ---- building blocks ----

        LinearLayout fullScreenColumn(String title, String body) {
            LinearLayout col = column();
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.setClipChildren(false);
            col.addView(text(title, 57, TEXT, 700), fill());
            TextView b = text(body, 31, TEXT2, 400);
            b.setPadding(0, n(14), 0, 0);
            col.addView(b, fill());
            return col;
        }

        View wrap(LinearLayout col) {
            FrameLayout root = new FrameLayout(c);
            root.setBackgroundColor(0xF20E1012);
            // A fixed-width column inside the 80px safe area: long lines wrap, nothing gets cut off.
            root.addView(col, new FrameLayout.LayoutParams(n(1500), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            root.setFocusable(true);
            root.setFocusableInTouchMode(true);
            root.setDefaultFocusHighlightEnabled(false);
            return root;
        }

        LinearLayout.LayoutParams fill() {
            return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        }

        LinearLayout column() {
            LinearLayout l = new LinearLayout(c);
            l.setOrientation(LinearLayout.VERTICAL);
            return l;
        }

        TextView text(String s, int size, int color, int weight) {
            TextView t = new TextView(c);
            t.setText(s);
            t.setTextColor(color);
            t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * px);
            t.setTypeface(font(c, weight));
            t.setGravity(Gravity.CENTER_HORIZONTAL);
            t.setSingleLine(false);
            t.setMaxLines(4);
            return t;
        }

        GradientDrawable rounded(int color, int radius) {
            GradientDrawable d = new GradientDrawable();
            d.setColor(color);
            d.setCornerRadius(radius * px);
            return d;
        }

        WindowManager.LayoutParams params(boolean takesRemote) {
            int flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            if (!takesRemote) flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            return new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        }

        boolean add(View v, WindowManager.LayoutParams lp) {
            try {
                v.setAlpha(0f);
                wm.addView(v, lp);
                v.animate().alpha(1f).setDuration(300).start();
                v.requestFocus();
                showing = v;
                mine = v;
                // Turning the TV off clears any reminder, so nothing is waiting when it comes back on.
                screenOff = new BroadcastReceiver() {
                    public void onReceive(Context ctx, Intent i) { remove(); }
                };
                c.registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        void remove() {
            if (mine == null || showing != mine) return;
            try { wm.removeView(mine); } catch (Exception ignored) { }
            if (screenOff != null) {
                try { c.unregisterReceiver(screenOff); } catch (Exception ignored) { }
                screenOff = null;
            }
            showing = null;
        }

        void pause() {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            wasPlaying = am != null && am.isMusicActive();
            if (wasPlaying) media(KeyEvent.KEYCODE_MEDIA_PAUSE);
        }

        void resume() {
            if (wasPlaying) media(KeyEvent.KEYCODE_MEDIA_PLAY); // only if we paused something
        }

        void media(int key) {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
        }

        int n(float v) { return Math.round(v * px); }
    }

    /** Volume and mute keep working while a reminder is up. */
    private static boolean isPassThrough(int key) {
        return key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN
                || key == KeyEvent.KEYCODE_VOLUME_MUTE;
    }

    private static final Typeface[] fonts = new Typeface[9];

    /** The home screen's font (Atkinson Hyperlegible Next, variable weight). */
    static Typeface font(Context c, int weight) {
        int i = Math.max(1, Math.min(8, weight / 100));
        if (fonts[i] == null) {
            try {
                fonts[i] = new Typeface.Builder(c.getAssets(), "fonts/ahn.ttf")
                        .setFontVariationSettings("'wght' " + weight).build();
            } catch (Exception e) {
                fonts[i] = Typeface.create("sans-serif", weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
            }
        }
        return fonts[i];
    }

    private static List<String[]> pick(String[][] from, int count, Random r) {
        List<String[]> all = new ArrayList<>();
        Collections.addAll(all, from);
        Collections.shuffle(all, r);
        return all.subList(0, Math.min(count, all.size()));
    }

    private Nudge() { }
}
