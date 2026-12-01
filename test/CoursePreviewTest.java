package com.hubu.energy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;

public final class CoursePreviewTest {
    private static void check(boolean ok, String name) { if (!ok) throw new AssertionError(name); }
    public static void main(String[] args) throws Exception {
        JSONObject f = new JSONObject(new String(Files.readAllBytes(Paths.get("test/course-preview-cases.json")),StandardCharsets.UTF_8));
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT);
        TimeZone zone = TimeZone.getTimeZone("Asia/Shanghai");
        format.setTimeZone(zone);
        JSONArray courses=f.getJSONArray("courses"),slots=f.getJSONArray("slots"),cases=f.getJSONArray("cases");
        for (int i=0;i<cases.length();i++) {
            JSONObject row=cases.getJSONObject(i);
            String at=row.getString("at");
            Calendar now=Calendar.getInstance(zone);now.setTime(format.parse(at));
            TimetableData.DisplayDay view=TimetableData.displayDay(row.optBoolean("empty")?new JSONArray():courses,slots,
                    row.optString("termStart",f.getString("termStart")),now);
            JSONArray names=new JSONArray();
            for(JSONObject course:view.courses)names.put(course.getString("name"));
            check(view.dateKey().equals(row.getString("date"))&&view.week==row.getInt("week")
                    &&view.tomorrow==row.getBoolean("tomorrow")&&view.incomplete==row.getBoolean("incomplete")
                    &&names.toString().equals(row.getJSONArray("courses").toString())
                    &&view.nextChange==format.parse(row.getString("next")).getTime(),at+" "+names);
        }
        Calendar now=Calendar.getInstance(zone);now.setTime(format.parse("2026-11-22T20:00:00"));
        JSONArray moved=new JSONArray();
        for(int i=0;i<courses.length();i++)if(i!=1)moved.put(courses.getJSONObject(i));
        check(TimetableData.displayDay(moved,slots,f.getString("termStart"),now).tomorrow,"widget recalculates after removing last course");
        System.out.println("Widget course preview: shared fixtures and rescheduling after edits passed");
    }
}
