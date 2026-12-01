package com.hubu.energy;

import android.app.PendingIntent;
import android.app.AlarmManager;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Build;
import android.view.View;
import android.widget.RemoteViews;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.*;

public class EnergyWidgetProvider extends AppWidgetProvider {
    static final String PREFS = "energy_data";
    private static final String REFRESH = "com.hubu.energy.REFRESH_COURSE_WIDGET";
    static final String DATE_EXTRA = "course_date";
    @Override public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent.getAction();
        if (REFRESH.equals(action) || Intent.ACTION_DATE_CHANGED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                || Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED".equals(action)) refresh(context);
    }
    static void refresh(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        updateAll(context, manager, manager.getAppWidgetIds(new ComponentName(context, EnergyWidgetProvider.class)));
    }
    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) { updateAll(context, manager, ids); }
    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) { updateAll(context,manager,new int[]{id}); }
    @Override public void onDisabled(Context context) { arm(context,0); }
    static void updateAll(Context context, AppWidgetManager manager, int[] ids) {
        if (ids.length == 0) { arm(context,0); return; }
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray timetable = TimetableData.array(prefs,"timetable"), slots = TimetableData.array(prefs,"timetable_slots");
        TimetableData.DisplayDay preview = TimetableData.displayDay(timetable,slots,prefs.getString("term_start",""),Calendar.getInstance());
        int week = preview.week;
        List<JSONObject> courses = preview.courses;
        String day = new String[]{"周日","周一","周二","周三","周四","周五","周六"}[preview.date.get(Calendar.DAY_OF_WEEK)-1];
        Intent openIntent = new Intent(context, MainActivity.class).putExtra("page", "timetable")
                .putExtra(DATE_EXTRA,preview.dateKey()).setData(android.net.Uri.parse("hubu-assistant:course/"+preview.dateKey()))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(context, 71, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        for (int id : ids) {
            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_energy);
            views.setTextViewText(R.id.widget_title, (preview.tomorrow?"明天课程预告":"今日课程")+" / "+day);
            views.setTextViewText(R.id.widget_week, week > 0 ? "第" + week + "周" : "学期课表");
            String empty = timetable.length()==0 ? "点击导入学期课表" : week == 0 ? "请先设置第一周的周一日期" : week < 0 ? "学期尚未开始" : courses.isEmpty() ? (preview.tomorrow?"明天":"今天")+"没有已安排的课程" : "";
            views.setTextViewText(R.id.widget_empty, empty);
            views.setViewVisibility(R.id.widget_empty, empty.isEmpty() ? View.GONE : View.VISIBLE);
            views.removeAllViews(R.id.widget_courses);
            int height = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 300);
            int limit = Math.max(1, Math.min(6, (height-45)/84));
            for (int i=0; i<Math.min(limit,courses.size()); i++) {
                JSONObject course = courses.get(i);
                RemoteViews row = new RemoteViews(context.getPackageName(),R.layout.widget_course);
                row.setTextViewText(R.id.course_start,TimetableData.time(slots,course,false));
                row.setTextViewText(R.id.course_end,TimetableData.time(slots,course,true));
                row.setTextViewText(R.id.course_name,course.optString("name"));
                row.setTextViewText(R.id.course_detail,"第"+course.optString("sections")+"节 | "+fallback(course,"room","教室未提供")+" | "+fallback(course,"teacher","教师未提供"));
                int[] vivid={0xff19a8dc,0xffe0b51a,0xffec59b8,0xffb969df};
                int accent=course.optString("color").matches("#[0-9a-fA-F]{6}")?TimetableData.color(course):vivid[i%vivid.length];
                row.setInt(R.id.course_color,"setBackgroundColor",accent);
                views.addView(R.id.widget_courses,row);
            }
            String footer=courses.size()>limit?"另有 "+(courses.size()-limit)+" 门课程":"";
            if(preview.incomplete) footer=footer.isEmpty()?"下课时间不完整":footer+" · 下课时间不完整";
            views.setTextViewText(R.id.widget_more,footer);
            views.setViewVisibility(R.id.widget_more,footer.isEmpty()?View.GONE:View.VISIBLE);
            views.setOnClickPendingIntent(R.id.widget_root,open);
            manager.updateAppWidget(id,views);
        }
        arm(context,timetable.length()==0||week==0?0:preview.nextChange);
    }

    private static String fallback(JSONObject course,String key,String other) {
        String value=course.optString(key).trim();return value.isEmpty()?other:value;
    }
    private static void arm(Context context,long at) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        Intent intent = new Intent(context,EnergyWidgetProvider.class).setAction(REFRESH);
        PendingIntent pending = PendingIntent.getBroadcast(context,73,intent,PendingIntent.FLAG_IMMUTABLE);
        if (at == 0) { alarms.cancel(pending); return; }
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
            try { alarms.setExactAndAllowWhileIdle(AlarmManager.RTC,at,pending); return; }
            catch (SecurityException revoked) { /* Permission can change after the check. */ }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC,at,pending);
    }
}
