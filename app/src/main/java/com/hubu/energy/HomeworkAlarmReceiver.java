package com.hubu.energy;

import android.content.*;

public final class HomeworkAlarmReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        XxtRuntime runtime = XxtRuntime.get(context);
        runtime.reminder.reconcile(true);
        runtime.scheduleWork();
    }
}
