package com.hubu.energy;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.*;
import org.json.*;

/** Delivers one notification from the latest cache and schedules the next wakeup. Main thread only. */
final class HomeworkReminder {
    static final String ENABLED = "xxt_hw_system", ACTION = "com.hubu.energy.HOMEWORK_ALARM";
    static final String CHANNEL = "homework", HISTORY = "xxt_hw_history";
    private static final int NOTIFICATION_ID = 5055;
    private final Context context;
    private final XxtStore store;
    private final AlarmManager alarms;
    private final NotificationManager notifications;
    private long scheduled = Long.MIN_VALUE;
    private boolean scheduledExact;

    HomeworkReminder(Context context, XxtStore store) {
        this.context = context; this.store = store;
        alarms = context.getSystemService(AlarmManager.class);
        notifications = context.getSystemService(NotificationManager.class);
    }

    boolean enabled() { return store.prefs.getBoolean(ENABLED, false); }
    boolean exact() { return Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms(); }
    boolean posting() {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        if (Build.VERSION.SDK_INT >= 24 && !notifications.areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = notifications.getNotificationChannel(CHANNEL);
            if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        }
        return true;
    }

    void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "学习通作业", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("已同步的未交作业及截止倒计时");
            notifications.createNotificationChannel(channel);
        }
    }

    void save(JSONObject settings) throws JSONException {
        String mode = settings.getString("mode");
        if (!"deadline".equals(mode) && !"daily".equals(mode)) throw new IllegalArgumentException("请选择提醒方式");
        String daily = HomeworkSchedule.clocks(HomeworkSchedule.daily(settings.getString("times")));
        String start = settings.getString("start"), end = settings.getString("end");
        int from = HomeworkSchedule.minute(start), to = HomeworkSchedule.minute(end);
        boolean quiet = settings.getBoolean("quiet"), enable = settings.getBoolean("enabled");
        if (quiet && from == to) throw new IllegalArgumentException("免打扰开始和结束时间不能相同");
        SharedPreferences p = store.prefs;
        SharedPreferences.Editor edit = p.edit().putBoolean(ENABLED, enable).putString("xxt_hw_mode", mode)
                .putString("xxt_hw_daily", daily).putBoolean("xxt_hw_quiet", quiet)
                .putString("xxt_hw_quiet_start", start).putString("xxt_hw_quiet_end", end);
        if (enable && (!enabled() || !mode.equals(mode()) || !daily.equals(daily())))
            edit.putLong("xxt_hw_daily_since", System.currentTimeMillis());
        edit.apply();
        if (enable) createChannel();
        reconcile(false);
    }

    private String mode() { return store.prefs.getString("xxt_hw_mode", "deadline"); }
    private String daily() { return store.prefs.getString("xxt_hw_daily", HomeworkSchedule.DEFAULT_DAILY); }
    private boolean quiet() { return store.prefs.getBoolean("xxt_hw_quiet", true); }
    private String start() { return store.prefs.getString("xxt_hw_quiet_start", "00:00"); }
    private String end() { return store.prefs.getString("xxt_hw_quiet_end", "08:00"); }

    JSONObject settings() throws JSONException {
        return new JSONObject().put("enabled", enabled()).put("mode", mode()).put("times", daily())
                .put("quiet", quiet()).put("start", start()).put("end", end())
                .put("posting", posting()).put("exact", exact());
    }

    void reconcile(boolean force) {
        if (force) scheduled = Long.MIN_VALUE;
        SharedPreferences p = store.prefs;
        String scope = store.account() + ":" + p.getLong("xxt_storage_epoch", 0);
        try {
            JSONObject saved = new JSONObject(p.getString(HISTORY, "{}"));
            String previousScope = saved.optString("scope");
            if (!scope.equals(previousScope)) {
                notifications.cancel(NOTIFICATION_ID);
                saved = new JSONObject();
            }
            if (!enabled() || !store.connected() || p.getBoolean("demo", false)) {
                if (!scope.equals(previousScope)) p.edit().remove(HISTORY).apply();
                notifications.cancel(NOTIFICATION_ID);
                arm(Long.MAX_VALUE);
                return;
            }
            if (!posting()) { arm(Long.MAX_VALUE); return; }
            long now = System.currentTimeMillis();
            HomeworkSchedule.Config config = new HomeworkSchedule.Config(mode(),
                    p.getString("xxt_hw_hours", HomeworkSchedule.DEFAULT_HOURS), daily(), quiet(), start(), end());
            HomeworkSchedule.History history = new HomeworkSchedule.History(saved, now);
            history.dailySince = Math.max(history.dailySince, p.getLong("xxt_hw_daily_since", 0));
            JSONArray visible = store.visible(now);
            List<HomeworkSchedule.Task> tasks = new ArrayList<>();
            Set<String> active = new HashSet<>();
            for (int i = 0; i < visible.length(); i++) {
                JSONObject item = visible.optJSONObject(i);
                if (item == null || !"homework".equals(item.optString("kind"))) continue;
                String id = item.optString("id");
                long deadline = item.optLong("deadlineMillis");
                if (id.isEmpty() || deadline <= now) continue;
                HomeworkSchedule.Task task = new HomeworkSchedule.Task(id, item.optString("title"), item.optString("course"), deadline);
                tasks.add(task); active.add(task.key);
            }
            JSONArray shown = saved.optJSONArray("shown");
            if (shown != null) for (int i = 0; i < shown.length(); i++) if (!active.contains(shown.optString(i))) {
                notifications.cancel(NOTIFICATION_ID); shown = null; break;
            }
            HomeworkSchedule.Decision decision = HomeworkSchedule.evaluate(tasks, config, history, now, TimeZone.getDefault());
            if (!decision.due.isEmpty()) {
                shown = new JSONArray();
                for (HomeworkSchedule.Task task : decision.due.keySet()) shown.put(task.key);
                if (!post(decision.due.keySet(), now)) { arm(Long.MAX_VALUE); return; }
            }
            decision.delivered(history);
            JSONObject after = history.json().put("scope", scope).put("shown", shown);
            if (!after.toString().equals(p.getString(HISTORY, ""))) p.edit().putString(HISTORY, after.toString()).apply();
            arm(decision.next);
        } catch (JSONException | IllegalArgumentException badSettings) {
            arm(Long.MAX_VALUE);
        }
    }

    private void arm(long next) {
        boolean exact = exact();
        if (next == scheduled && exact == scheduledExact) return;
        Intent intent = new Intent(context, HomeworkAlarmReceiver.class).setAction(ACTION);
        PendingIntent wake = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        if (next == Long.MAX_VALUE) alarms.cancel(wake);
        else {
            long time = Math.max(next, System.currentTimeMillis() + 50);
            if (exact) {
                try { alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, wake); }
                catch (SecurityException revoked) {
                    exact = false; alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, wake);
                }
            } else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, wake);
        }
        scheduled = next; scheduledExact = exact;
    }

    @SuppressLint("MissingPermission") // Posting is gated above; also handle removal during delivery.
    private boolean post(Set<HomeworkSchedule.Task> items, long now) {
        if (!posting()) return false;
        createChannel();
        PendingIntent open = PendingIntent.getActivity(context, NOTIFICATION_ID,
                new Intent(context, MainActivity.class).putExtra("page", "tasks")
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        builder.setSmallIcon(R.drawable.ic_homework_notification).setContentIntent(open).setAutoCancel(true)
                .setCategory(Notification.CATEGORY_REMINDER).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
        HomeworkSchedule.Task first = items.iterator().next();
        String soonest = HomeworkSchedule.remaining(first.deadline - now);
        if (items.size() == 1) {
            String body = (first.course.isEmpty() ? "" : first.course + " · ") + soonest + "截止";
            builder.setContentTitle(first.title).setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body));
        } else {
            Notification.InboxStyle style = new Notification.InboxStyle().setBigContentTitle(items.size() + " 份作业未交");
            int count = 0;
            for (HomeworkSchedule.Task item : items) {
                if (count++ == 5) break;
                style.addLine(item.title + " · " + HomeworkSchedule.remaining(item.deadline - now) + "截止");
            }
            if (items.size() > 5) style.setSummaryText("还有 " + (items.size() - 5) + " 份，点此查看全部");
            builder.setContentTitle(items.size() + " 份作业未交").setContentText(first.title + " · " + soonest + "截止").setStyle(style);
        }
        try { notifications.notify(NOTIFICATION_ID, builder.build()); return true; }
        catch (SecurityException revoked) { return false; }
    }
}
