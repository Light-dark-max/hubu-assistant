package com.hubu.energy;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.*;
import java.util.concurrent.*;

public final class HomeworkSyncWorker extends Worker {
    private volatile XxtClient client;
    private volatile int token = -1;

    public HomeworkSyncWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    @NonNull @Override public Result doWork() {
        XxtRuntime runtime = XxtRuntime.get(getApplicationContext());
        if (isStopped() || runtime.loginOpen() || !runtime.store.backgroundAllowed()) return Result.success();
        CountDownLatch done = new CountDownLatch(1);
        client = runtime.client;
        token = client.syncBackground(done::countDown);
        if (token < 0) return Result.success();
        if (isStopped() || runtime.loginOpen()) client.cancelBackground(token);
        try {
            done.await(8, TimeUnit.MINUTES);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } finally {
            client.cancelBackground(token);
        }
        return Result.success();
    }

    @Override public void onStopped() {
        XxtClient running = client;
        if (running != null && token >= 0) running.cancelBackground(token);
    }
}
