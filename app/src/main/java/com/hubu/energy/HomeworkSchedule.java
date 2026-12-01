package com.hubu.energy;

import java.util.*;
import org.json.*;

/** Local reminder policy, independent of Android delivery and of the network. */
final class HomeworkSchedule {
    static final long MINUTE = 60_000L, DAY = 86_400_000L;
    static final String DEFAULT_HOURS = "24, 6, 1", DEFAULT_DAILY = "08:00, 18:00";

    static int minute(String text) {
        if (!text.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
            throw new IllegalArgumentException("请输入 HH:mm 格式的时间，例如 08:00");
        return Integer.parseInt(text.substring(0, 2)) * 60 + Integer.parseInt(text.substring(3));
    }

    static String clock(int minute) {
        return String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60);
    }

    static SortedSet<Integer> daily(String text) {
        SortedSet<Integer> times = new TreeSet<>();
        for (String value : text.replace('，', ',').split(",", -1)) times.add(minute(value.trim()));
        if (times.size() > 8) throw new IllegalArgumentException("每天最多设置 8 个提醒时间");
        return times;
    }

    static String clocks(SortedSet<Integer> times) {
        StringBuilder out = new StringBuilder();
        for (int time : times) {
            if (out.length() > 0) out.append(", ");
            out.append(clock(time));
        }
        return out.toString();
    }

    static final class Config {
        final boolean daily;
        final SortedSet<Integer> times;
        final List<Long> offsets = new ArrayList<>();
        final int quietStart, quietEnd;
        Config(String mode, String hours, String times, boolean quiet, String start, String end) {
            daily = "daily".equals(mode);
            this.times = daily(times);
            for (String hour : hours.split(","))
                offsets.add(Math.max(1L, Math.round(Double.parseDouble(hour.trim()) * 3_600_000L)));
            quietStart = quiet ? minute(start) : -1;
            quietEnd = quiet ? minute(end) : -1;
        }
    }

    static final class Task {
        final String key, title, course;
        final long deadline;
        Task(String id, String title, String course, long deadline) {
            key = id + ":" + deadline; this.title = title; this.course = course; this.deadline = deadline;
        }
    }

    static final class Entry {
        final long firstSeen;
        final Set<Long> fired = new HashSet<>();
        Entry(long firstSeen) { this.firstSeen = firstSeen; }
    }

    static final class History {
        final Map<String, Entry> entries = new HashMap<>();
        final Map<Integer, Integer> days = new HashMap<>();
        long dailySince;
        History(JSONObject source, long now) {
            dailySince = source.optLong("dailySince", now);
            JSONObject tasks = source.optJSONObject("tasks"), daily = source.optJSONObject("daily");
            if (tasks != null) for (Iterator<String> keys = tasks.keys(); keys.hasNext();) {
                String key = keys.next();
                JSONObject item = tasks.optJSONObject(key);
                if (item == null) continue;
                Entry entry = new Entry(item.optLong("seen", now));
                JSONArray fired = item.optJSONArray("fired");
                if (fired != null) for (int i = 0; i < fired.length(); i++) entry.fired.add(fired.optLong(i));
                entries.put(key, entry);
            }
            if (daily != null) for (int slot = 0; slot < 1440; slot++)
                if (daily.has(Integer.toString(slot))) days.put(slot, daily.optInt(Integer.toString(slot)));
        }
        JSONObject json() throws JSONException {
            JSONObject tasks = new JSONObject(), daily = new JSONObject();
            for (Map.Entry<String, Entry> row : entries.entrySet()) {
                Entry entry = row.getValue();
                tasks.put(row.getKey(), new JSONObject().put("seen", entry.firstSeen).put("fired", new JSONArray(entry.fired)));
            }
            for (Map.Entry<Integer, Integer> row : days.entrySet()) daily.put(row.getKey().toString(), row.getValue());
            return new JSONObject().put("tasks", tasks).put("daily", daily).put("dailySince", dailySince);
        }
    }

    static final class Decision {
        final Map<Task, Set<Long>> due = new LinkedHashMap<>();
        final Map<Integer, Integer> slots = new HashMap<>();
        long next = Long.MAX_VALUE;
        void upcoming(long time) { if (time < next) next = time; }
        void delivered(History history) {
            for (Map.Entry<Task, Set<Long>> item : due.entrySet())
                history.entries.get(item.getKey().key).fired.addAll(item.getValue());
            history.days.putAll(slots);
        }
    }

    static Decision evaluate(List<Task> tasks, Config config, History history, long now, TimeZone zone) {
        Decision out = new Decision();
        Calendar today = Calendar.getInstance(zone);
        today.setTimeInMillis(now);
        Set<String> active = new HashSet<>();
        List<Task> pending = new ArrayList<>();
        for (Task task : tasks) {
            if (task.deadline <= now) continue;
            pending.add(task); active.add(task.key);
            if (!history.entries.containsKey(task.key)) history.entries.put(task.key, new Entry(now));
        }
        // Keep sent markers for temporarily hidden tasks, but never accumulate expired deadlines.
        for (Iterator<Map.Entry<String, Entry>> it = history.entries.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, Entry> row = it.next();
            if (!active.contains(row.getKey()) && (row.getValue().fired.isEmpty() || expired(row.getKey(), now)))
                it.remove();
        }
        Collections.sort(pending, (a, b) -> Long.compare(a.deadline, b.deadline));
        long nowAllowed = allowed(now, config, zone);
        if (config.daily) {
            for (int slot : config.times) {
                for (int day = -1; day <= 1; day++) {
                    Calendar date = (Calendar) today.clone();
                    date.add(Calendar.DAY_OF_YEAR, day);
                    int key = dayKey(date);
                    Integer last = history.days.get(slot);
                    if (last != null && key <= last) continue;
                    long raw = at(date, slot, 0);
                    long time = allowed(raw, config, zone);
                    if (raw < history.dailySince || now - time >= DAY) continue;
                    if (time <= now && nowAllowed == now) {
                        out.slots.put(slot, key);
                        for (Task task : pending) if (history.entries.get(task.key).firstSeen <= time)
                            out.due.put(task, Collections.emptySet());
                    } else {
                        long trigger = Math.max(time, nowAllowed);
                        for (Task task : pending) if (task.deadline > trigger) {
                            out.upcoming(trigger);
                            break;
                        }
                    }
                }
            }
        } else for (Task task : pending) {
            Entry entry = history.entries.get(task.key);
            for (long offset : config.offsets) {
                if (entry.fired.contains(offset)) continue;
                long raw = Math.max(task.deadline - offset, Math.min(entry.firstSeen, now));
                long time = Math.max(allowed(raw, config, zone), nowAllowed);
                if (time >= task.deadline) continue;
                if (time <= now) {
                    Set<Long> due = out.due.get(task);
                    if (due == null) { due = new HashSet<>(); out.due.put(task, due); }
                    due.add(offset);
                } else out.upcoming(time);
            }
        }
        return out;
    }

    private static boolean expired(String key, long now) {
        try { return Long.parseLong(key.substring(key.lastIndexOf(':') + 1)) <= now; }
        catch (RuntimeException invalid) { return true; }
    }

    private static long allowed(long time, Config config, TimeZone zone) {
        if (config.quietStart < 0) return time;
        Calendar date = Calendar.getInstance(zone);
        date.setTimeInMillis(time);
        int minute = date.get(Calendar.HOUR_OF_DAY) * 60 + date.get(Calendar.MINUTE);
        boolean wraps = config.quietStart > config.quietEnd;
        boolean quiet = wraps ? minute >= config.quietStart || minute < config.quietEnd
                : minute >= config.quietStart && minute < config.quietEnd;
        return quiet ? at(date, config.quietEnd, wraps && minute >= config.quietStart ? 1 : 0) : time;
    }

    private static long at(Calendar date, int minute, int days) {
        Calendar local = (Calendar) date.clone();
        local.add(Calendar.DAY_OF_YEAR, days);
        local.set(Calendar.HOUR_OF_DAY, minute / 60);
        local.set(Calendar.MINUTE, minute % 60);
        local.set(Calendar.SECOND, 0); local.set(Calendar.MILLISECOND, 0);
        // In the repeated fall-back hour Calendar may choose the later occurrence.
        return local.getTimeInMillis();
    }

    private static int dayKey(Calendar date) {
        return date.get(Calendar.YEAR) * 1000 + date.get(Calendar.DAY_OF_YEAR);
    }

    static String remaining(long millis) {
        long minutes = Math.max(0, millis / MINUTE);
        if (minutes == 0) return "不到 1 分钟";
        long hours = minutes / 60, rest = minutes % 60;
        return "还有 " + (hours > 0 ? hours + " 小时" : "")
                + (rest > 0 ? (hours > 0 ? " " : "") + rest + " 分" : "");
    }
}
