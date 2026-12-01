package com.hubu.energy;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.text.ParsePosition;
import java.util.*;
import java.util.regex.*;

final class TimetableData {
    static int color(JSONObject course) {
        String color = course.optString("color");
        if (color.matches("#[0-9a-fA-F]{6}")) return android.graphics.Color.parseColor(color);
        int[] palette = {0xffbd76b2,0xff4cabc7,0xffcd9b3f,0xffb7a346,0xffd28d73,0xffab75c3};
        return palette[(int) ((course.optString("name").hashCode() & 0xffffffffL) % palette.length)];
    }
    static void validateEdits(JSONArray courses) throws Exception {
        if (courses.length() > 500) throw new Exception("课程安排不能超过 500 条");
        for (int i=0; i<courses.length(); i++) {
            JSONObject c = courses.getJSONObject(i);
            if (c.optString("name").trim().isEmpty() || c.optString("name").length()>100 || c.optString("teacher").length()>100 || c.optString("room").length()>100) throw new Exception("课程名称、教师或教室不正确");
            double day=c.optDouble("weekday",0);
            if (day<1 || day>7 || day!=Math.floor(day)) throw new Exception("星期不正确");
            if (c.has("color") && !c.optString("color").matches("#[0-9a-fA-F]{6}")) throw new Exception("课程颜色不正确");
            String sections=c.optString("sections");
            if (!sections.matches("\\d{1,2}(?:-\\d{1,2}){0,15}")) throw new Exception("节次不正确");
            int previous=0;
            for (String part:sections.split("-")) { int n=Integer.parseInt(part); if(n<1||n>16||previous>0&&n!=previous+1)throw new Exception("节次必须连续且在 1–16 节之间"); previous=n; }
            String rule=c.optString("weeks").replaceAll("\\s", "").replace('，',',').replace('、',',').replace('－','-').replace('—','-').replace('~','-').replace('至','-').replaceAll("[（(]([单双])周[）)]", "$1周");
            if (!rule.matches("\\d+(?:-\\d+)?(?:,\\d+(?:-\\d+)?)*(?:单周|双周)?")) throw new Exception("周次格式不正确");
            for (String part:rule.replaceAll("[单双]周$", "").split(",")) { String[] ends=part.split("-"); int first=Integer.parseInt(ends[0]),last=Integer.parseInt(ends[ends.length-1]); if(first<1||last>30||first>last)throw new Exception("周次必须在 1–30 之间"); }
            boolean any=false;for(int w=1;w<=30;w++)if(inWeek(rule,w)){any=true;break;}if(!any)throw new Exception("所选周次没有上课周");
        }
    }
    static int week(String start, Calendar today) {
        try {
            if (!start.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) return 0;
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT); f.setLenient(false);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date parsed = f.parse(start, new ParsePosition(0));
            if (parsed == null) return 0;
            Calendar first = new GregorianCalendar(f.getTimeZone()); first.setTime(parsed);
            if (first.get(Calendar.DAY_OF_WEEK) != Calendar.MONDAY) return 0;
            Calendar a = new GregorianCalendar(TimeZone.getTimeZone("UTC")), b = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
            a.clear(); b.clear();
            a.set(first.get(Calendar.YEAR), first.get(Calendar.MONTH), first.get(Calendar.DAY_OF_MONTH));
            b.set(today.get(Calendar.YEAR), today.get(Calendar.MONTH), today.get(Calendar.DAY_OF_MONTH));
            long days = (b.getTimeInMillis() - a.getTimeInMillis()) / 86400000L;
            return days < 0 ? -1 : (int) (days / 7) + 1;
        } catch (Exception e) { return 0; }
    }
    static boolean inWeek(String rule, int week) {
        if (week < 1) return false;
        if (rule.contains("单") && week % 2 == 0 || rule.contains("双") && week % 2 != 0) return false;
        Matcher m = Pattern.compile("(\\d+)(?:\\s*[-－—~至]\\s*(\\d+))?").matcher(rule);
        while (m.find()) {
            int first = Integer.parseInt(m.group(1)), last = m.group(2) == null ? first : Integer.parseInt(m.group(2));
            if (week >= first && week <= last) return true;
        }
        return false;
    }
    static int section(JSONObject course, boolean last) {
        Matcher m = Pattern.compile("\\d+").matcher(course.optString("sections"));
        int n = 0;
        while (m.find()) { n = Integer.parseInt(m.group()); if (!last) return n; }
        return n;
    }
    static JSONArray array(SharedPreferences prefs, String key) {
        try { return new JSONArray(prefs.getString(key, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
    static List<JSONObject> coursesOn(JSONArray courses, Calendar date, int week) {
        List<JSONObject> out = new ArrayList<>();
        int weekday = (date.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1;
        for (int i = 0; i < courses.length(); i++) {
            JSONObject c = courses.optJSONObject(i);
            if (c != null && c.optInt("weekday") == weekday && inWeek(c.optString("weeks"), week)) out.add(c);
        }
        Collections.sort(out, (a,b) -> Integer.compare(section(a,false),section(b,false)));
        return out;
    }
    static String time(JSONArray slots, JSONObject course, boolean end) {
        int target = section(course, end);
        for (int i = 0; target > 0 && i < slots.length(); i++) {
            JSONObject slot = slots.optJSONObject(i);
            JSONArray sections = slot == null ? null : slot.optJSONArray("sections");
            if (sections != null && sections.length() > 0 && target == sections.optInt(end ? sections.length()-1 : 0)) {
                String value = slot.optString(end ? "end" : "start");
                if (clockMinute(value) >= 0) return value;
            }
        }
        return target > 0 ? "第" + target + "节" : "时间未提供";
    }

    private static int clockMinute(String value) {
        if (!value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) return -1;
        return Integer.parseInt(value.substring(0, 2)) * 60 + Integer.parseInt(value.substring(3));
    }

    static final class DisplayDay {
        final Calendar date;
        final int week;
        final List<JSONObject> courses;
        final boolean tomorrow, incomplete;
        final long nextChange;
        DisplayDay(Calendar date, int week, List<JSONObject> courses, boolean tomorrow, boolean incomplete, long nextChange) {
            this.date=date; this.week=week; this.courses=courses; this.tomorrow=tomorrow;
            this.incomplete=incomplete; this.nextChange=nextChange;
        }
        String dateKey() {
            return String.format(Locale.ROOT, "%04d-%02d-%02d", date.get(Calendar.YEAR),
                    date.get(Calendar.MONTH)+1,date.get(Calendar.DAY_OF_MONTH));
        }
    }

    static DisplayDay displayDay(JSONArray timetable, JSONArray slots, String termStart, Calendar now) {
        Calendar next = (Calendar) now.clone();
        next.add(Calendar.DAY_OF_MONTH,1);
        long midnight = atMinute(next,0);
        int week = week(termStart,now), nextWeek = week(termStart,next);
        List<JSONObject> courses = coursesOn(timetable,now,week);
        boolean tomorrow = false, incomplete = false;
        long nextChange = midnight;
        if (timetable.length() > 0 && week != 0) {
            if (week < 0) tomorrow = nextWeek == 1;
            else if (courses.isEmpty()) tomorrow = true;
            else {
                long lastEnd = Long.MIN_VALUE;
                for (JSONObject course : courses) {
                    int end = clockMinute(time(slots,course,true));
                    int start = clockMinute(time(slots,course,false));
                    if (end < 0 || start >= end) incomplete = true;
                    else lastEnd = Math.max(lastEnd,atMinute(now,end));
                }
                if (!incomplete) {
                    tomorrow = now.getTimeInMillis() >= lastEnd;
                    if (!tomorrow) nextChange = Math.min(nextChange,lastEnd);
                }
            }
        }
        return tomorrow ? new DisplayDay(next,nextWeek,coursesOn(timetable,next,nextWeek),true,false,nextChange)
                : new DisplayDay(now,week,courses,false,incomplete,nextChange);
    }

    // Match Date.setHours on a repeated wall time by choosing its first occurrence.
    private static long atMinute(Calendar date, int minute) {
        Calendar wall = (Calendar) date.clone();
        wall.set(Calendar.HOUR_OF_DAY,minute/60); wall.set(Calendar.MINUTE,minute%60);
        wall.set(Calendar.SECOND,0); wall.set(Calendar.MILLISECOND,0);
        long instant = wall.getTimeInMillis();
        TimeZone zone = wall.getTimeZone();
        int overlap = zone.getOffset(instant-86_400_000L)-zone.getOffset(instant);
        if (overlap > 0) {
            Calendar earlier = (Calendar) wall.clone();
            earlier.setTimeInMillis(instant-overlap);
            if (earlier.get(Calendar.DAY_OF_YEAR)==wall.get(Calendar.DAY_OF_YEAR)
                    && earlier.get(Calendar.HOUR_OF_DAY)==wall.get(Calendar.HOUR_OF_DAY)
                    && earlier.get(Calendar.MINUTE)==wall.get(Calendar.MINUTE)) return instant-overlap;
        }
        return instant;
    }
}
