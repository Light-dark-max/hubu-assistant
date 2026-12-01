package com.hubu.energy;

import java.util.*;
import org.json.*;
import static com.hubu.energy.XxtTest.ok;

public final class HomeworkScheduleTest {
    private static final TimeZone ZONE = TimeZone.getTimeZone("Asia/Shanghai");
    private static long at(int day, String time) {
        return XxtStore.millis(String.format(Locale.ROOT,"2026-11-%02dT%s:00+08:00",day,time));
    }
    private static HomeworkSchedule.Task task(String id, int day, String time) {
        return new HomeworkSchedule.Task(id,id,"测试课程",at(day,time));
    }
    private static HomeworkSchedule.History fresh(long start) {
        return new HomeworkSchedule.History(new JSONObject(),start);
    }
    public static void main(String[] args) throws Exception {
        HomeworkSchedule.Config deadline = new HomeworkSchedule.Config("deadline","24, 6, 1","08:00, 18:00",true,"23:00","08:00");
        HomeworkSchedule.Task assignment = task("作业",28,"10:30");
        HomeworkSchedule.Task expires = task("夜间截止",28,"05:00");
        List<HomeworkSchedule.Task> both = Arrays.asList(assignment, expires);
        HomeworkSchedule.History history = fresh(at(27,"00:00"));
        HomeworkSchedule.evaluate(both,deadline,history,at(27,"00:00"),ZONE);
        HomeworkSchedule.Decision previous = HomeworkSchedule.evaluate(both,deadline,history,at(27,"10:30"),ZONE);
        previous.delivered(history);
        HomeworkSchedule.Decision silent = HomeworkSchedule.evaluate(both,deadline,history,at(28,"04:45"),ZONE);
        ok(silent.due.isEmpty()&&silent.next==at(28,"08:00"),"strict quiet window, even near deadline");
        history = new HomeworkSchedule.History(history.json(),at(28,"08:00"));
        HomeworkSchedule.Decision morning = HomeworkSchedule.evaluate(both,deadline,history,at(28,"08:00"),ZONE);
        ok(morning.due.size()==1&&morning.due.containsKey(assignment)&&morning.next==at(28,"09:30"),"one morning reminder with no expired homework and next tier preserved");
        ok(HomeworkSchedule.remaining(assignment.deadline-at(28,"08:00")).equals("还有 2 小时 30 分"),"remaining recalculated");
        morning.delivered(history);
        ok(HomeworkSchedule.evaluate(both,deadline,history,at(28,"08:00"),ZONE).due.isEmpty(),"duplicate or restarted receiver");
        HomeworkSchedule.Decision delayed = HomeworkSchedule.evaluate(both,deadline,history,at(28,"09:45"),ZONE);
        ok(delayed.due.get(assignment).size()==1&&HomeworkSchedule.remaining(assignment.deadline-at(28,"09:45")).equals("还有 45 分"),"late wakeup still uses current time");
        delayed.delivered(history);
        HomeworkSchedule.Task moved = task("作业",28,"11:30");
        ok(HomeworkSchedule.evaluate(Collections.singletonList(moved),deadline,history,at(28,"09:50"),ZONE).due.containsKey(moved),"reschedule a changed deadline");

        HomeworkSchedule.Task night = task("多档合并",28,"08:15");
        HomeworkSchedule.History multi = fresh(at(27,"18:00"));
        HomeworkSchedule.Decision before = HomeworkSchedule.evaluate(Collections.singletonList(night),deadline,multi,at(27,"18:00"),ZONE);
        before.delivered(multi);
        HomeworkSchedule.Decision grouped = HomeworkSchedule.evaluate(Collections.singletonList(night),deadline,multi,at(28,"08:00"),ZONE);
        ok(grouped.due.size()==1&&grouped.due.get(night).size()==2,"two skipped thresholds produce just one task line");
        grouped.delivered(multi);
        HomeworkSchedule.evaluate(Collections.emptyList(),deadline,multi,at(28,"08:02"),ZONE);
        ok(HomeworkSchedule.evaluate(Collections.singletonList(night),deadline,multi,at(28,"08:05"),ZONE).due.isEmpty(),"restoring hidden task does not re-alert");

        HomeworkSchedule.Config daily = new HomeworkSchedule.Config("daily","24, 6, 1","00:30, 07:00, 08:00, 18:00, 23:30",true,"23:00","08:00");
        HomeworkSchedule.Task afternoon = task("较晚截止",28,"21:00");
        HomeworkSchedule.History schedule = fresh(at(27,"20:00"));
        List<HomeworkSchedule.Task> dailyTasks = Arrays.asList(afternoon,assignment,expires);
        ok(HomeworkSchedule.evaluate(dailyTasks,daily,schedule,at(27,"23:30"),ZONE).next==at(28,"08:00"),"daily quiet start");
        HomeworkSchedule.Decision digest = HomeworkSchedule.evaluate(dailyTasks,daily,schedule,at(28,"08:00"),ZONE);
        ok(digest.slots.size()==4&&digest.due.size()==2&&digest.due.keySet().iterator().next()==assignment,"overnight daily slots collapse and items sort by deadline");
        digest.delivered(schedule);
        ok(HomeworkSchedule.evaluate(dailyTasks,daily,schedule,at(28,"08:00"),ZONE).due.isEmpty(),"daily time dedup");
        HomeworkSchedule.Decision evening = HomeworkSchedule.evaluate(dailyTasks,daily,schedule,at(28,"18:00"),ZONE);
        ok(evening.due.size()==1&&evening.due.containsKey(afternoon),"evening fixed time");
        ok(HomeworkSchedule.evaluate(Collections.emptyList(),daily,schedule,at(28,"18:00"),ZONE).due.isEmpty(),"daily suppress empty digest");
        HomeworkSchedule.History newAccount = fresh(at(28,"12:00"));
        ok(HomeworkSchedule.evaluate(dailyTasks,daily,newAccount,at(28,"12:00"),ZONE).due.isEmpty(),"no replay of old daily slots on enable or account switch");
        ok(HomeworkSchedule.clocks(HomeworkSchedule.daily("18:00，08:00,08:00")).equals("08:00, 18:00"),"normalizes fixed times");
        XxtTest.rejects(()->HomeworkSchedule.daily("24:00"),"reject invalid time");
        XxtTest.rejects(()->HomeworkSchedule.daily("00:00,01:00,02:00,03:00,04:00,05:00,06:00,07:00,08:00"),"limit daily slots");

        XxtStore store = new XxtStore(XxtTest.prefs());
        store.select("test-account");
        JSONArray items = new JSONArray().put(XxtParser.task("hidden","homework","隐藏","课程","未交").put("deadline","2026-11-28T10:30:00+08:00"))
                .put(XxtParser.task("done","homework","已交","课程","待批阅").put("deadline","2026-11-28T10:30:00+08:00"))
                .put(XxtParser.task("unknown","homework","时间未知","课程","未交"))
                .put(XxtParser.task("valid","homework","正常","课程","未交").put("deadline","2027-11-28T10:30:00+08:00"));
        store.save(new JSONObject().put("parts",new JSONObject().put("homework:course",new JSONObject().put("time",at(27,"13:00")).put("items",items))));
        store.visibility(new JSONObject().put("type","task").put("key","homework:hidden").put("hidden",true));
        JSONArray list = store.visible(at(28,"08:00"));
        ok(list.length()==2&&list.getJSONObject(0).getLong("deadlineMillis")==0
                &&list.getJSONObject(1).getLong("deadlineMillis")==at(28,"10:30"),"cache excludes hidden and completed and uses corrected deadline");
        ok(store.visible(at(28,"11:00")).length()==1,"corrected deadline expires consistently");
        System.out.println("Homework schedules: configurable slots, quiet hours, catch-up, duplicates, delayed delivery and current cache passed");
    }
}
