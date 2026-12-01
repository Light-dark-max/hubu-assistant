package com.hubu.energy;

import android.annotation.SuppressLint;
import android.appwidget.AppWidgetManager;
import android.content.*;
import android.os.*;
import androidx.work.*;
import java.util.concurrent.TimeUnit;

/** Shared by the activity and WorkManager in the same app process. */
final class XxtRuntime {
    private static final String PERIODIC = "learning-homework-refresh";
    @SuppressLint("StaticFieldLeak") // get() only passes the application context; UI callback is detached on destroy.
    private static XxtRuntime instance;
    final XxtStore store;
    final XxtClient client;
    final HomeworkReminder reminder;
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable ui;
    private Boolean workEnabled;
    private String observedAccount = "";
    private long observedRevision = -1;
    private volatile boolean loginOpen;

    static synchronized XxtRuntime get(Context context) {
        if (instance == null) instance = new XxtRuntime(context.getApplicationContext());
        return instance;
    }

    private XxtRuntime(Context context) {
        this.context = context;
        store = new XxtStore(context.getSharedPreferences(EnergyWidgetProvider.PREFS, Context.MODE_PRIVATE));
        reminder = new HomeworkReminder(context, store);
        client = new XxtClient(store, () -> main.post(this::changed));
        if (store.loginRequired()) {
            client.status = "login"; client.message = "学习通需要重新登录，已缓存的待办仍可查看";
        }
    }

    void attach(Runnable update) { ui = update; }
    void detach(Runnable update) { if (ui == update) ui = null; }
    boolean loginOpen() { return loginOpen; }
    void loginOpen(boolean open) { loginOpen = open; }

    private void changed() {
        String account = store.account();
        long revision = store.cacheVersion();
        if (!account.equals(observedAccount) || revision != observedRevision) {
            observedAccount = account;
            observedRevision = revision;
            reminder.reconcile(false);
        }
        scheduleWork();
        if (ui != null) ui.run();
        else if (!"refreshing".equals(client.status)) {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            TasksWidgetProvider.updateAll(context, manager, manager.getAppWidgetIds(new ComponentName(context, TasksWidgetProvider.class)));
        }
    }

    void scheduleWork() {
        boolean enabled = store.backgroundAllowed();
        if (workEnabled != null && workEnabled == enabled) return;
        workEnabled = enabled;
        WorkManager manager = WorkManager.getInstance(context);
        if (!enabled) { manager.cancelUniqueWork(PERIODIC); return; }
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(HomeworkSyncWorker.class, 2, TimeUnit.HOURS)
                .setInitialDelay(2, TimeUnit.HOURS)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build();
        manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request);
    }
}
