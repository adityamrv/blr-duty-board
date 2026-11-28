package in.adityamrv.dutyboard;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * BA positive home-screen widget.
 * The case is one JSON object in SharedPreferences ("state"), shared with the web app through BaWidgetPlugin:
 * {start, i, res, stop, refused, log:{stepIndex: ms}, ticks:{}, upd}. Steps 0-7 are the protocol, 8 is the result.
 * Next on the widget needs two taps within 4 seconds, so a stray touch never moves a step.
 * Alarms at 10, 15, 20 and 25 minutes refresh the widget colour and post a notification, also with the phone locked.
 */
public class BaWidgetProvider extends AppWidgetProvider {
    static final String A_START = "in.adityamrv.dutyboard.BA_START";
    static final String A_NEXT = "in.adityamrv.dutyboard.BA_NEXT";
    static final String A_DISARM = "in.adityamrv.dutyboard.BA_DISARM";
    static final String A_MS = "in.adityamrv.dutyboard.BA_MILESTONE";
    static final String CHANNEL = "ba_positive";
    static final int RESULT_STEP = 8;
    static final int[] MARKS = {10, 15, 20, 25};
    static final long MIN = 60000L;

    // Short titles; the full text of each step is in the app (index.html, BP_STEPS). Keep the two lists in the same order.
    static final String[] STEPS = {
            "Tell the subject: first test positive",
            "Phone IOCC + department. Ask for a witness",
            "First printout: subject signs it",
            "Appendix I: subject signs, chooses machine",
            "Note machine details. Subject may rinse",
            "15th min: witness and subject here?",
            "Control test on the chosen machine",
            "Second test at 20 to 25 min",
            "Second test result: open the app"
    };

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("ba_widget", Context.MODE_PRIVATE);
    }

    static JSONObject load(Context c) {
        try {
            String s = prefs(c).getString("state", "");
            if (s == null || s.isEmpty() || s.equals("null")) return new JSONObject();
            return new JSONObject(s);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static void store(Context c, JSONObject o) {
        prefs(c).edit().putString("state", o.toString()).apply();
    }

    static long num(JSONObject o, String k) {
        if (o == null || !o.has(k) || o.isNull(k)) return 0L;
        return o.optLong(k, 0L);
    }

    static String str(JSONObject o, String k) {
        if (o == null || !o.has(k) || o.isNull(k)) return "";
        return o.optString(k, "");
    }

    /** Called by the app whenever its copy of the case changes. */
    static void saveFromApp(Context c, String json) {
        prefs(c).edit().putString("state", json == null ? "" : json).apply();
        schedule(c);
        refresh(c);
    }

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        schedule(c);
        refresh(c);
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        super.onReceive(c, intent);
        String a = intent.getAction();
        if (a == null) return;
        long now = System.currentTimeMillis();
        try {
            if (A_START.equals(a)) {
                JSONObject s = new JSONObject();
                s.put("start", now);
                s.put("i", 0);
                s.put("log", new JSONObject());
                s.put("ticks", new JSONObject());
                s.put("upd", now);
                store(c, s);
                prefs(c).edit().putLong("armed", 0).apply();
                schedule(c);
            } else if (A_NEXT.equals(a)) {
                JSONObject s = load(c);
                if (num(s, "start") > 0) {
                    long armed = prefs(c).getLong("armed", 0);
                    if (now - armed < 4000) {
                        int i = s.optInt("i", 0);
                        if (i < RESULT_STEP) {
                            JSONObject log = s.optJSONObject("log");
                            if (log == null) log = new JSONObject();
                            log.put(String.valueOf(i), now);
                            s.put("log", log);
                            s.put("i", i + 1);
                            s.put("upd", now);
                            store(c, s);
                        }
                        prefs(c).edit().putLong("armed", 0).apply();
                    } else {
                        prefs(c).edit().putLong("armed", now).apply();
                        alarm(c, now + 4200, A_DISARM, 0, 90);
                    }
                }
            } else if (A_MS.equals(a)) {
                milestone(c, intent.getIntExtra("min", 0));
            }
        } catch (JSONException ignored) {
        }
        refresh(c);
    }

    // ---------- alarms ----------

    static PendingIntent broadcast(Context c, String action, int min, int code) {
        Intent i = new Intent(c, BaWidgetProvider.class).setAction(action).putExtra("min", min);
        return PendingIntent.getBroadcast(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void alarm(Context c, long at, String action, int min, int code) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = broadcast(c, action, min, code);
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }

    /** Milestone alarms follow the case: set while it runs, cleared once there is a result or no case. */
    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        for (int m : MARKS) am.cancel(broadcast(c, A_MS, m, m));
        JSONObject s = load(c);
        long start = num(s, "start");
        if (start == 0 || num(s, "stop") > 0 || !str(s, "res").isEmpty()) return;
        long now = System.currentTimeMillis();
        for (int m : MARKS) {
            long at = start + m * MIN;
            if (at > now) alarm(c, at, A_MS, m, m);
        }
    }

    static void milestone(Context c, int m) {
        JSONObject s = load(c);
        long start = num(s, "start");
        if (start == 0 || num(s, "stop") > 0 || !str(s, "res").isEmpty()) return;
        long late = System.currentTimeMillis() - (start + m * MIN);
        if (late < -60000 || late > 3 * MIN) return;   // stale alarm (time changed, phone was off)
        String text;
        switch (m) {
            case 10: text = "10 min: subject should be back in the BA room"; break;
            case 15: text = "15 min: witness and subject must be here. Escalate if not"; break;
            case 20: text = "20 min: do the second test now (window 20 to 25 min)"; break;
            default: text = "25 min: window closing. No third test. Call the Medical Manager"; break;
        }
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                if (nm.getNotificationChannel(CHANNEL) == null) {
                    NotificationChannel ch = new NotificationChannel(CHANNEL, "BA positive timer", NotificationManager.IMPORTANCE_HIGH);
                    ch.setDescription("10, 15, 20 and 25 minute marks of a BA positive case");
                    ch.enableVibration(true);
                    ch.setVibrationPattern(new long[]{0, 400, 200, 400, 200, 400});
                    nm.createNotificationChannel(ch);
                }
                b = new Notification.Builder(c, CHANNEL);
            } else {
                b = new Notification.Builder(c);
                b.setPriority(Notification.PRIORITY_HIGH);
                b.setDefaults(Notification.DEFAULT_ALL);
            }
            b.setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("BA positive · " + m + ":00")
                    .setContentText(text)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setAutoCancel(true)
                    .setContentIntent(openApp(c));
            nm.notify(7700 + m, b.build());
        } catch (Exception ignored) {
        }
    }

    // ---------- widget ----------

    static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class)
                .putExtra("ba_open", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 77, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static String hm(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    static void refresh(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (m == null) return;
        int[] ids = m.getAppWidgetIds(new ComponentName(c, BaWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        m.updateAppWidget(ids, build(c));
    }

    static RemoteViews build(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.ba_widget);
        PendingIntent open = openApp(c);
        v.setOnClickPendingIntent(R.id.ba_root, open);
        JSONObject s = load(c);
        long start = num(s, "start");

        if (start == 0) {
            v.setViewVisibility(R.id.ba_idle, View.VISIBLE);
            v.setViewVisibility(R.id.ba_run, View.GONE);
            v.setInt(R.id.ba_root, "setBackgroundResource", R.drawable.ba_bg_run);
            v.setOnClickPendingIntent(R.id.ba_startbtn, broadcast(c, A_START, 0, 80));
            v.setOnClickPendingIntent(R.id.ba_entertime, open);
            return v;
        }

        v.setViewVisibility(R.id.ba_idle, View.GONE);
        v.setViewVisibility(R.id.ba_run, View.VISIBLE);
        long now = System.currentTimeMillis();
        long stop = num(s, "stop");
        String res = str(s, "res");
        int i = Math.max(0, Math.min(s.optInt("i", 0), RESULT_STEP + 1));
        long el = Math.max(0, (stop > 0 ? stop : now) - start);
        v.setChronometer(R.id.ba_chrono, SystemClock.elapsedRealtime() - el, null, stop == 0);

        long mins = el / MIN;
        int bg = R.drawable.ba_bg_run;
        String phase;
        if (!res.isEmpty() || stop > 0) {
            phase = res.equals("neg") ? "Second test negative" : res.equals("pos") ? "Second test positive" : res.equals("ref") ? "Second test refused" : "Second test done";
        } else if (mins >= 25) {
            phase = "Past 25 min";
            bg = R.drawable.ba_bg_red;
        } else if (mins >= 20) {
            phase = "SECOND TEST NOW";
            bg = R.drawable.ba_bg_green;
        } else if (mins >= 15) {
            phase = "Escalate if anyone missing";
            bg = R.drawable.ba_bg_amber;
        } else if (mins >= 10) {
            phase = "Witness by " + hm(start + 15 * MIN);
        } else {
            phase = "Subject back by " + hm(start + 10 * MIN);
        }
        v.setInt(R.id.ba_root, "setBackgroundResource", bg);
        v.setTextViewText(R.id.ba_phase, phase);
        v.setTextViewText(R.id.ba_due, "Test " + hm(start + 20 * MIN) + "–" + hm(start + 25 * MIN) + " UTC");

        if (i >= RESULT_STEP) {
            v.setTextViewText(R.id.ba_step, i > RESULT_STEP ? "Finish the checklist in the app" : "Step 9 of 9 · " + STEPS[RESULT_STEP]);
            v.setTextViewText(R.id.ba_next, "Open app ›");
            v.setInt(R.id.ba_next, "setBackgroundResource", R.drawable.ba_btn);
            v.setOnClickPendingIntent(R.id.ba_next, open);
        } else {
            v.setTextViewText(R.id.ba_step, "Step " + (i + 1) + " of 9 · " + STEPS[i]);
            boolean armed = now - prefs(c).getLong("armed", 0) < 4000;
            v.setTextViewText(R.id.ba_next, armed ? "Tap again to confirm ✓" : "Next step ›");
            v.setInt(R.id.ba_next, "setBackgroundResource", armed ? R.drawable.ba_btn_armed : R.drawable.ba_btn);
            v.setTextColor(R.id.ba_next, armed ? Color.parseColor("#0C141F") : Color.WHITE);
            v.setOnClickPendingIntent(R.id.ba_next, broadcast(c, A_NEXT, 0, 81));
        }
        return v;
    }
}
