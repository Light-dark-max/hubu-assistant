package com.hubu.energy;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Main-thread view state with one worker for login and account queries. */
final class QzxyClient {
    interface Listener { void show(JSONObject state); }
    interface DryerCodeResult { void show(String code, String message); }
    private final Listener listener;
    private final QzxyApi api = new QzxyApi();
    private final QzxySessionStore store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private QzxyApi.Session session;
    private Future<?> pending;
    private int generation;
    private boolean ready, busy, demo, closed;
    private String message = "", balance = "", billMonth = "", selectedMonth = months()[0];
    private JSONArray rows;
    private QzxyApi.Device device;
    private QzxyApi.Session deviceSession;
    private QzxyApi.Usage usage;
    private Map<String, QzxyApi.WasherMode> deviceModes = Collections.emptyMap();
    private Map<String, QzxyApi.WasherMode> previewModes = Collections.emptyMap();
    private String modePreviewMessage = "";
    private String modeSelection = "", washerOrder = "", hairOrder = "";
    private String deviceStatus = "", recoveryMac = "", pendingScan = "";
    private boolean unresolvedStart;
    private boolean scanPending;

    boolean canScan() { return !busy && recoveryMac.isEmpty(); }
    boolean preventDemo() { return !demo && (busy || !recoveryMac.isEmpty()); }

    QzxyClient(Context context, Listener listener) {
        this.listener = listener;
        store = new QzxySessionStore(context);
    }

    void show(boolean demoMode) {
        if (closed) return;
        if (demo != demoMode) { cancel(); demo = demoMode; message = ""; }
        if (demo) { publish(); return; }
        if (!ready && !busy) {
            int request = begin();
            pending = worker.submit(() -> {
                QzxyApi.Session restored = store.load();
                done(request, () -> {
                    ready = true;
                    session = restored;
                    if (session == null) {
                        if (!pendingScan.isEmpty()) message = "已识别设备码。登录后即可查看设备并启用。";
                        publish();
                    }
                    else {
                        recoveryMac = store.active(session);
                        if (!recoveryMac.isEmpty()) lookup(recoveryMac);
                        else if (!pendingScan.isEmpty()) { String mac = pendingScan; pendingScan = ""; lookup(mac); }
                        else if (scanPending) { scanPending = false; publish(); }
                        else query(selectedMonth);
                    }
                });
            });
        } else if (session != null && !busy && !pendingScan.isEmpty() && recoveryMac.isEmpty()) {
            String mac = pendingScan; pendingScan = ""; lookup(mac);
        } else if (refreshRecoveredHair()) {
            return;
        } else if (session != null && !busy && device == null && balance.isEmpty() && rows == null) query(selectedMonth);
        else {
            if (session == null && !pendingScan.isEmpty()) message = "已识别设备码。登录后即可查看设备并启用。";
            publish();
        }
    }

    boolean refreshRecoveredHair() {
        if (closed || demo || busy || session == null || !hairRecovery() || deviceSession == null) return false;
        hairAction("check");
        return true;
    }

    void login(String body) {
        if (closed || demo || busy || !ready || session != null) return;
        String phone, password;
        try {
            JSONObject payload = new JSONObject(body);
            phone = payload.getString("phone").trim();
            password = payload.getString("password");
            if (!phone.matches("1[0-9]{10}") || password.trim().isEmpty() || password.length() > 128)
                throw new JSONException("Invalid input");
        } catch (Exception e) {
            message = "请输入正确的手机号和趣智校园密码。";
            publish();
            return;
        }
        int request = begin();
        pending = worker.submit(() -> {
            try {
                QzxyApi.Session value = api.login(phone, password);
                done(request, () -> {
                    session = value;
                    rememberAndQuery(value);
                });
            } catch (Exception e) {
                fail(request, e instanceof QzxyApi.Rejected
                        ? "趣智校园未接受登录，请检查手机号和密码，或在官方 App 中确认账号。"
                        : "暂时无法连接趣智校园，请稍后再试。");
            }
        });
    }

    private void rememberAndQuery(QzxyApi.Session account) {
        int request = begin();
        String month = selectedMonth;
        int storeRevision = store.revision();
        pending = worker.submit(() -> {
            boolean saved = store.save(account, storeRevision);
            if (Thread.currentThread().isInterrupted()) return;
            String queuedMac = store.active(account);
            done(request, () -> {
                recoveryMac = queuedMac;
                if (!queuedMac.isEmpty()) lookup(queuedMac);
                else if (!pendingScan.isEmpty()) { String mac = pendingScan; pendingScan = ""; lookup(mac); }
                else if (saved) query(month);
                else {
                    int next = begin();
                    pending = worker.submit(() -> load(next, account, month, "本次已登录，下次打开可能需要重新登录。"));
                }
            });
        });
    }

    void query(String month) {
        if (closed || demo || busy || session == null) return;
        String[] valid = months();
        if (month.isEmpty()) month = selectedMonth;
        final String target = java.util.Arrays.asList(valid).contains(month) ? month : valid[0];
        selectedMonth = target;
        QzxyApi.Session account = session;
        int request = begin();
        pending = worker.submit(() -> load(request, account, target, ""));
    }

    private void load(int request, QzxyApi.Session account, String month, String note) {
        String result = null;
        JSONArray items = null;
        try { result = api.wallet(account); }
        catch (QzxyApi.Rejected e) { if (e.expired) { expired(request); return; } }
        catch (Exception ignored) { /* Let the independent bill query proceed. */ }
        if (Thread.currentThread().isInterrupted()) return;
        try { items = api.bills(account, month); }
        catch (QzxyApi.Rejected e) { if (e.expired) { expired(request); return; } }
        catch (Exception ignored) { /* Keep previously displayed data when available. */ }
        String wallet = result;
        JSONArray bills = items;
        done(request, () -> {
            if (wallet != null) balance = wallet;
            if (bills != null) { rows = bills; billMonth = month; }
            String problem = wallet == null && bills == null ? "余额和账单暂时无法刷新，请稍后重试。"
                    : wallet == null ? "余额暂时无法刷新。" : bills == null ? "账单暂时无法刷新。" : "";
            message = note + problem;
            if (!pendingScan.isEmpty() && recoveryMac.isEmpty()) {
                String mac = pendingScan;
                pendingScan = "";
                lookup(mac);
            } else publish();
        });
    }

    private void expired(int request) {
        done(request, () -> {
            cancel();
            store.clearSession();
            session = null; balance = ""; rows = null; billMonth = "";
            device = null; deviceSession = null; usage = null; recoveryMac = ""; unresolvedStart = false;
            message = "趣智校园登录已失效。请在官方 App 核对设备是否仍在运行，再重新登录。";
            publish();
        });
    }

    void logout() {
        if (busy) return;
        if (!recoveryMac.isEmpty()) {
            message = canResolveHair() ? "如果吹风已结束，请点「已确认吹风结束」，然后退出登录。"
                    : "请先核对当前设备状态，再退出登录。";
            publish();
        } else logout(true);
    }
    private void logout(boolean announce) {
        cancel();
        store.clear();
        session = null; balance = ""; rows = null; billMonth = ""; selectedMonth = months()[0];
        device = null; deviceSession = null; usage = null; recoveryMac = ""; unresolvedStart = false; pendingScan = "";
        ready = true;
        message = announce ? "已退出趣智校园。" : "";
        if (announce) publish();
    }

    void clearResults() {
        balance = ""; rows = null; billMonth = ""; message = "";
        publish();
    }

    void fetchDryerCode(boolean forScannedDevice, DryerCodeResult result) {
        if (closed || demo || busy || session == null) return;
        QzxyApi.Device target = forScannedDevice ? device : null;
        if (forScannedDevice && (target == null || target.kind != QzxyApi.Kind.HAIR_DRYER)) return;
        QzxyApi.Session account = session;
        int request = begin();
        pending = worker.submit(() -> {
            try {
                QzxyApi.Session routed = account;
                if (target != null) {
                    if (target.project.isEmpty() || "0".equals(target.project)) throw new QzxyApi.NoProjectAccount();
                    routed = api.deviceAccount(account, target);
                }
                String code = api.dryerCode(routed);
                done(request, () -> {
                    publish();
                    result.show(code, code.isEmpty() ? "该项目暂无已启用的使用码。请在趣智校园 App 查看或启用后重试。" : "");
                });
            } catch (Exception e) {
                if (isExpired(e)) expired(request);
                else done(request, () -> {
                    publish();
                    result.show("", e instanceof QzxyApi.NoProjectAccount
                            ? "无法确认这台机器所属的项目账户。请在趣智校园 App 扫码核对。"
                            : "暂时无法查询吹风机使用码，请重试或打开趣智校园 App。");
                });
            }
        });
    }

    void checkDeviceModes() {
        if (closed || demo || busy || session == null || device == null || !device.hasPreviewOnlyModes()) return;
        QzxyApi.Device target = device;
        QzxyApi.Session account = session;
        previewModes = Collections.emptyMap();
        if (!target.canReadModes()) {
            modePreviewMessage = "设备资料缺少项目或型号，无法查询套餐。";
            publish();
            return;
        }
        modePreviewMessage = "正在查询套餐…";
        int request = begin();
        pending = worker.submit(() -> {
            try {
                QzxyApi.Session routed = api.deviceAccount(account, target);
                Map<String, QzxyApi.WasherMode> found = api.previewDeviceModes(routed, target);
                done(request, () -> {
                    previewModes = found;
                    modePreviewMessage = found.isEmpty()
                            ? "这个接口未返回可显示的套餐。"
                            : "已读取候选套餐，请与官方 App 核对名称、价格和时长。此处只查询，不启动。";
                    publish();
                });
            } catch (Exception e) {
                if (isExpired(e)) expired(request);
                else done(request, () -> {
                    modePreviewMessage = e instanceof QzxyApi.NoProjectAccount
                            ? "当前账号未关联这台设备的项目。"
                            : e instanceof QzxyApi.Rejected
                            ? "套餐查询未成功（" + ((QzxyApi.Rejected) e).error + "）。"
                            : "当前无法读取套餐，请稍后重试。";
                    publish();
                });
            }
        });
    }

    void lookup(String mac) {
        if (closed || demo || busy || session == null || !mac.matches("[A-F0-9]{12}")
                || (!recoveryMac.isEmpty() && !recoveryMac.equals(mac))) return;
        QzxyApi.Session account = session;
        device = null; deviceSession = null; usage = null;
        deviceModes = Collections.emptyMap(); modeSelection = ""; washerOrder = ""; hairOrder = "";
        previewModes = Collections.emptyMap(); modePreviewMessage = "";
        boolean recovering = !recoveryMac.isEmpty();
        deviceStatus = "正在查找设备…";
        int request = begin();
        pending = worker.submit(() -> {
            try {
                QzxyApi.Device value = api.device(account, mac);
                QzxyApi.Usage found = null;
                QzxyApi.Session routed = null;
                Map<String, QzxyApi.WasherMode> modes = Collections.emptyMap();
                String problem = value.kind == QzxyApi.Kind.TUMBLE_DRYER
                        ? "可查询这台独立烘干机的套餐。需要启动时，请用趣智校园 App。"
                        : value.unsupportedReason();
                if (value.supported) {
                    try {
                        routed = api.deviceAccount(account, value);
                        if (value.kind != QzxyApi.Kind.HAIR_DRYER) {
                            found = api.usage(routed, value);
                            if (value.kind == QzxyApi.Kind.WASHER && found == QzxyApi.Usage.IDLE && !recovering)
                                modes = api.washerModes(routed, value);
                        }
                    } catch (Exception e) {
                        if (isExpired(e)) throw e;
                        found = null;
                        problem = deviceProblem(e);
                    }
                }
                QzxyApi.Usage verified = found;
                QzxyApi.Session selectedAccount = routed;
                Map<String, QzxyApi.WasherMode> listedModes = modes;
                String failure = problem;
                done(request, () -> {
                    device = value;
                    deviceSession = selectedAccount;
                    if (value.kind == QzxyApi.Kind.HAIR_DRYER && selectedAccount != null) {
                        hairOrder = store.hairOrder(account, value.mac);
                        hairAction("check");
                    } else if (value.kind == QzxyApi.Kind.WASHER && verified != null) {
                        if (recovering && !verified.own()) washerUncertain();
                        else displayWasher(verified, listedModes, "");
                    } else if (verified != null) displayUsage(verified, "");
                    else {
                        deviceStatus = failure;
                        publish();
                    }
                });
            } catch (Exception e) {
                if (isExpired(e)) expired(request);
                else fail(request, "暂时无法确认此设备，请重新核对二维码，或到官方 App 查看。");
            }
        });
    }

    void scanStarted() { scanPending = true; }

    void scanFinished(String mac) {
        scanPending = false;
        if (mac.isEmpty()) return;
        if (session != null && !demo && !busy) { pendingScan = ""; lookup(mac); }
        else {
            pendingScan = mac;
            message = "已识别设备码。登录后即可查看设备并启用。";
            publish();
        }
    }

    void deviceAction(String action) {
        if (closed || demo || busy || session == null) return;
        if ("check".equals(action)) {
            if (device == null && !recoveryMac.isEmpty()) { lookup(recoveryMac); return; }
            if (device != null && deviceSession == null) { lookup(device.mac); return; }
        }
        if (device != null && device.kind == QzxyApi.Kind.WASHER && device.supported) {
            washerAction(action);
            return;
        }
        if (device != null && device.kind == QzxyApi.Kind.HAIR_DRYER && device.supported) {
            hairAction(action);
            return;
        }
        if (device == null || !device.supported || !action.equals(deviceAction())) return;
        QzxyApi.Session account = deviceSession;
        QzxyApi.Session loginAccount = session;
        QzxyApi.Device target = device;
        String prior = usage == null ? "" : usage.order;
        boolean starting = "start".equals(action), stopping = "stop".equals(action);
        boolean retryStartCheck = unresolvedStart;
        deviceStatus = starting ? "正在开启并核对设备状态…" : stopping ? "正在结束并核对设备状态…" : "正在核对设备状态…";
        int request = begin();
        pending = worker.submit(() -> {
            boolean mayBeActive = false;
            try {
                QzxyApi.Usage before = api.usage(account, target);
                if (starting && before == QzxyApi.Usage.IDLE) {
                    if (!store.markActive(loginAccount, target.mac)) throw new IllegalStateException("Unable to save recovery");
                    mayBeActive = true;
                    try { api.start(account, target); }
                    catch (Exception e) {
                        if (isExpired(e)) throw e;
                        int code = e instanceof QzxyApi.Rejected ? ((QzxyApi.Rejected) e).error : 0;
                        if (code == 306 || code == 307) {
                            done(request, () -> {
                                if (code == 307) { displayUsage(QzxyApi.Usage.OCCUPIED, ""); return; }
                                store.clearActive(); recoveryMac = ""; usage = null;
                                deviceStatus = deviceProblem(e); publish();
                            });
                            return;
                        }
                    }
                } else if (stopping && before.own() && prior.equals(before.order)) {
                    mayBeActive = true;
                    try { api.stop(account, target, before); }
                    catch (Exception e) { if (isExpired(e)) throw e; }
                } else if (!retryStartCheck) {
                    done(request, () -> displayUsage(before, stopping ? "订单状态已变化，未发送结束指令。" : ""));
                    return;
                }
                QzxyApi.Usage after = confirm(account, target, starting || retryStartCheck && !stopping);
                if (after != null) {
                    done(request, () -> {
                        String note = after == QzxyApi.Usage.IDLE && stopping ? (target.kind == QzxyApi.Kind.DRINKING ? "接水已结束。" : "用水已结束。")
                                : after == QzxyApi.Usage.IDLE && starting ? "未查到本次用水订单，请核对设备是否出水。" : "";
                        displayUsage(after, note);
                    });
                } else {
                    done(request, () -> uncertain(target, starting || retryStartCheck, stopping));
                }
            } catch (Exception e) {
                if (isExpired(e)) expired(request);
                else {
                    boolean started = starting && mayBeActive || retryStartCheck;
                    done(request, () -> {
                        if (started || stopping || !recoveryMac.isEmpty()) uncertain(target, started, stopping);
                        else {
                            usage = null; deviceStatus = deviceProblem(e); publish();
                        }
                    });
                }
            }
        });
    }

    private void washerAction(String action) {
        if (deviceSession == null) return;
        QzxyApi.WasherMode selected = null;
        if ("washerStart".equals(deviceAction()) && !modeSelection.isEmpty() && action.startsWith(modeSelection)) {
            selected = deviceModes.get(action.substring(modeSelection.length()));
            if (selected == null) return;
        } else if (!"check".equals(action)) return;

        QzxyApi.WasherMode mode = selected;
        QzxyApi.Device target = device;
        QzxyApi.Session account = deviceSession, login = session;
        String previousOrder = washerOrder;
        boolean recovering = !recoveryMac.isEmpty();
        deviceStatus = mode == null ? "正在查询设备状态…" : "正在核对模式和价格…";
        int request = begin();
        pending = worker.submit(() -> {
            boolean mayHaveStarted = false;
            String order = previousOrder;
            try {
                QzxyApi.Usage state = api.washerUsage(account, target, previousOrder);
                if (mode == null && recovering && !state.own()) {
                    String note = state == QzxyApi.Usage.OCCUPIED ? "设备已有订单，但未能确认是否为本次订单。" : "";
                    done(request, () -> washerUncertain(note));
                    return;
                }
                if (state != QzxyApi.Usage.IDLE) {
                    done(request, () -> displayWasher(state, Collections.emptyMap(),
                            mode == null ? "" : "设备已被占用，未发送启动请求。"));
                    return;
                }
                Map<String, QzxyApi.WasherMode> latestModes = api.washerModes(account, target);
                if (mode == null) {
                    done(request, () -> displayWasher(QzxyApi.Usage.IDLE, latestModes, ""));
                    return;
                }
                QzxyApi.WasherMode latest = latestModes.get(mode.id);
                if (latest == null || !mode.label.equals(latest.label) || !mode.price.equals(latest.price) || !mode.minutes.equals(latest.minutes)) {
                    done(request, () -> displayWasher(QzxyApi.Usage.IDLE, latestModes, "洗衣模式或价格已更新，请重新选择确认。"));
                    return;
                }
                if (!store.markActive(login, target.mac)) throw new IllegalStateException("Unable to save recovery");
                mayHaveStarted = true;
                try { order = api.startWasher(account, target, mode); }
                catch (QzxyApi.Rejected e) {
                    if (e.expired) throw e;
                    if (e.business) {
                        if (e.error == 307) {
                            QzxyApi.Usage current = api.washerUsage(account, target, "");
                            QzxyApi.Usage occupied = current.own() ? current : QzxyApi.Usage.OCCUPIED;
                            done(request, () -> displayWasher(occupied, Collections.emptyMap(), ""));
                        } else done(request, () -> {
                            clearRecovery();
                            usage = null;
                            deviceStatus = "设备启动未获批准" + (e.error == 0 ? "" : "（" + e.error + "）")
                                    + "。请核对余额、设备状态或在官方 App 中查看。";
                            publish();
                        });
                        return;
                    }
                } catch (java.io.IOException | JSONException ignored) { /* Command may have reached the device. */ }
                long deadline = android.os.SystemClock.elapsedRealtime() + 7500;
                for (int attempt = 0; attempt < 4 && android.os.SystemClock.elapsedRealtime() < deadline; attempt++) {
                    Thread.sleep(650);
                    QzxyApi.Usage status = api.washerUsage(account, target, order);
                    if (status.own()) {
                        done(request, () -> displayWasher(status, Collections.emptyMap(), ""));
                        return;
                    }
                }
                String startedOrder = order;
                done(request, () -> { washerOrder = startedOrder; washerUncertain(); });
            } catch (Exception e) {
                if (isExpired(e)) expired(request);
                else {
                    boolean uncertain = mayHaveStarted || recovering;
                    String startedOrder = order;
                    done(request, () -> {
                        if (uncertain) { washerOrder = startedOrder; washerUncertain(); }
                        else { usage = null; deviceStatus = deviceProblem(e); publish(); }
                    });
                }
            }
        });
    }

    private void displayWasher(QzxyApi.Usage value, Map<String, QzxyApi.WasherMode> modes, String note) {
        clearRecovery();
        usage = value;
        washerOrder = value.own() ? value.order : "";
        deviceModes = modes;
        modeSelection = modes.isEmpty() ? "" : "wash:" + UUID.randomUUID() + ":";
        if (value.own()) deviceStatus = (value.stage.isEmpty() ? "设备运行中。" : "运行状态：" + value.stage + "。") + " 程序结束后设备会自动停止。";
        else if (value == QzxyApi.Usage.OCCUPIED) deviceStatus = "设备已有订单，请核对状态或换一台。";
        else deviceStatus = modes.isEmpty() ? "设备空闲，但未提供可用的模式和价格。请用官方 App 核对。"
                : "设备空闲。请选一个模式，核对价格后再启动。";
        if (!note.isEmpty()) deviceStatus = note + " " + deviceStatus;
        publish();
    }

    private void hairAction(String action) {
        if (deviceSession == null) return;
        QzxyApi.WasherMode selected = null;
        boolean stopping = "hairStop".equals(action) && "hairStop".equals(deviceAction());
        if (!stopping && !"check".equals(action)) {
            if (!"hairStart".equals(deviceAction()) || modeSelection.isEmpty() || !action.startsWith(modeSelection)) return;
            selected = deviceModes.get(action.substring(modeSelection.length()));
            if (selected == null) return;
        }
        QzxyApi.WasherMode mode = selected;
        QzxyApi.Device target = device;
        QzxyApi.Session account = deviceSession, login = session;
        String previousOrder = hairOrder;
        boolean recovering = !recoveryMac.isEmpty();
        boolean loadingModes = mode == null && !stopping && !recovering && previousOrder.isEmpty();
        deviceStatus = loadingModes ? "正在查询吹风套餐…" : stopping ? "正在核对并结束吹风…"
                : mode == null ? "正在核对吹风机状态…" : "正在核对吹风套餐和价格…";
        int request = begin();
        pending = worker.submit(() -> {
            boolean sent = false;
            try {
                // Choosing a package does not require a start-result record, which may not exist yet.
                if (loadingModes) {
                    Map<String, QzxyApi.WasherMode> modes = api.hairModes(account, target);
                    done(request, () -> displayHair(QzxyApi.Usage.AWAITING_RESULT, modes, ""));
                    return;
                }
                // An old start-result can persist or return pending after use. Check the exact order's settlement independently.
                if (!previousOrder.isEmpty() && !stopping) {
                    String paid = readHairSettlement(account, target, previousOrder);
                    if (!paid.isEmpty()) { finishHair(request, paid); return; }
                }
                QzxyApi.Usage before = api.hairUsage(account, target, previousOrder, null);
                if (before.own()) {
                    if (!stopping || !previousOrder.equals(before.order)) {
                        done(request, () -> displayHair(before, Collections.emptyMap(), stopping ? "订单已变化，未发送结束请求。" : ""));
                        return;
                    }
                    sent = true;
                    try { api.stopHair(account, target, before); }
                    catch (Exception e) { if (isExpired(e) || e instanceof InterruptedException) throw e; }
                    QzxyApi.Usage after = confirmHair(account, login, target, previousOrder, null, true);
                    String paid = readHairSettlement(account, target, previousOrder);
                    if (after == QzxyApi.Usage.IDLE || !paid.isEmpty()) finishHair(request, paid);
                    else {
                        done(request, () -> hairUncertain("尚未确认吹风机已停止。请核对现场设备或官方 App。"));
                    }
                    return;
                }
                if (before == QzxyApi.Usage.OCCUPIED) {
                    done(request, () -> {
                        if (recovering) hairUncertain("设备有订单，但未能确认是本次订单。请到官方 App 核对。");
                        else displayHair(before, Collections.emptyMap(), "");
                    });
                    return;
                }
                if (!previousOrder.isEmpty()) {
                    if (before == QzxyApi.Usage.IDLE
                            && confirmHair(account, login, target, previousOrder, null, true) == QzxyApi.Usage.IDLE)
                        finishHair(request, readHairSettlement(account, target, previousOrder));
                    else done(request, () -> hairUncertain("吹风订单状态仍待确认，可再刷新或在官方 App 核对。"));
                    return;
                }
                if (!QzxyApi.canRequestHairStart(before, recovering, previousOrder)) {
                    done(request, () -> hairUncertain("暂未查到本次订单。请先核对设备和官方账单，避免重复扣费。"));
                    return;
                }
                Map<String, QzxyApi.WasherMode> modes = api.hairModes(account, target);
                QzxyApi.WasherMode latest = modes.get(mode.id);
                if (latest == null || !mode.label.equals(latest.label) || !mode.price.equals(latest.price) || !mode.minutes.equals(latest.minutes)) {
                    done(request, () -> displayHair(before, modes, "吹风套餐或价格已更新，请重新选择确认。"));
                    return;
                }
                if (!store.markActive(login, target.mac)) throw new IllegalStateException("Unable to save recovery");
                sent = true;
                boolean accepted = false;
                String rejection = "";
                try { api.startHair(account, target, latest); accepted = true; }
                catch (QzxyApi.Rejected e) {
                    if (e.expired) throw e;
                    // A timeout, duplicate click, or server error can leave the outcome ambiguous.
                    if (e.business && (e.error == 205 || e.error == 306 || e.error == 307 || e.error == 501 || e.error == 519)) {
                        done(request, () -> {
                            clearRecovery();
                            usage = null;
                            deviceStatus = "趣智校园未接受启动（" + e.error + "）。请核对设备状态或在官方 App 查看。";
                            publish();
                        });
                        return;
                    }
                    rejection = e.error == 0 ? "" : "（" + e.error + "）";
                } catch (java.io.IOException | JSONException ignored) { /* Check the order without repeating the paid request. */ }
                QzxyApi.Usage after = confirmHair(account, login, target, "", accepted ? latest : null, false);
                String code = rejection;
                if (after != null && after.own()) {
                    done(request, () -> displayHair(after, Collections.emptyMap(), ""));
                } else {
                    done(request, () -> hairUncertain("尚未确认吹风机已启动" + code + "。请核对设备和官方账单，避免重复扣费。"));
                }
            } catch (Exception e) {
                if (isExpired(e)) expired(request);
                else if (!(e instanceof InterruptedException)) {
                    boolean uncertain = sent || recovering;
                    done(request, () -> {
                        if (uncertain) hairUncertain((stopping ? "尚未确认吹风机已停止。" : "尚未核对清楚吹风订单。")
                                + "请检查现场设备或官方 App。");
                        else if (mode != null) {
                            deviceStatus = "启动请求尚未发送。" + deviceProblem(e);
                            publish();
                        } else {
                            usage = null;
                            deviceStatus = "暂时无法读取吹风套餐。可重新查询或在官方 App 查看。";
                            publish();
                        }
                    });
                }
            }
        });
    }

    private QzxyApi.Usage confirmHair(QzxyApi.Session account, QzxyApi.Session login, QzxyApi.Device target, String order,
                                     QzxyApi.WasherMode mode, boolean stopping) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 10000;
        QzxyApi.Usage pendingOrder = null;
        int idleCount = 0;
        for (int attempt = 0; attempt < 6 && android.os.SystemClock.elapsedRealtime() < deadline; attempt++) {
            Thread.sleep(1000);
            try {
                QzxyApi.Usage state = api.hairUsage(account, target, order, mode);
                if (stopping) {
                    idleCount = state == QzxyApi.Usage.IDLE ? idleCount + 1 : 0;
                    if (idleCount >= 2) return state;
                } else if (state.own()) {
                    store.rememberHairOrder(login, target.mac, state.order);
                    if (state.running) return state;
                    order = state.order;
                    pendingOrder = state;
                }
            } catch (Exception e) {
                if (isExpired(e)) throw e;
                idleCount = 0;
            }
        }
        return pendingOrder;
    }

    private String readHairSettlement(QzxyApi.Session account, QzxyApi.Device target, String order) throws QzxyApi.Rejected {
        try { return api.hairSettlement(account, target, order); }
        catch (Exception e) {
            if (isExpired(e)) throw (QzxyApi.Rejected) e;
            return ""; // The bill can still be unavailable, even after the order disappears.
        }
    }

    private void finishHair(int request, String amount) {
        String note = amount.isEmpty() ? "吹风订单已结束，结算金额请稍后查账单。" : "吹风已结束，结算 ¥ " + amount + "。";
        done(request, () -> {
            displayHair(QzxyApi.Usage.IDLE, Collections.emptyMap(), note);
            query(selectedMonth);
        });
    }

    private void displayHair(QzxyApi.Usage value, Map<String, QzxyApi.WasherMode> modes, String note) {
        usage = value;
        deviceModes = modes;
        modeSelection = modes.isEmpty() ? "" : "hair:" + UUID.randomUUID() + ":";
        if (value.own()) {
            if (recoveryMac.isEmpty() && !device.mac.equals(store.active(session))) store.markActive(session, device.mac);
            recoveryMac = device.mac;
            hairOrder = value.order;
            store.rememberHairOrder(session, device.mac, hairOrder);
            deviceStatus = value.running
                    ? "正在吹风" + (value.stage.isEmpty() ? "" : " · " + value.stage) + "。套餐到时设备会自动停止。"
                    : "已查到吹风订单，设备是否运行仍待确认。";
        } else if (value == QzxyApi.Usage.OCCUPIED) {
            deviceStatus = "设备已有订单，请前往官方 App 核对或换一台。";
        } else {
            if (!recoveryMac.isEmpty() || !hairOrder.isEmpty()) clearRecovery();
            hairOrder = "";
            if (modes.isEmpty()) deviceStatus = note.isEmpty() ? "这台设备没有返回可用套餐，可重新查询或在官方 App 核对。" : note;
            else deviceStatus = "请选择吹风套餐，核对价格和时长后再启动。";
        }
        if (!note.isEmpty() && !note.equals(deviceStatus)) deviceStatus = note + " " + deviceStatus;
        publish();
    }

    private void hairUncertain(String note) {
        usage = null;
        recoveryMac = device.mac;
        String saved = store.hairOrder(session, recoveryMac);
        if (!saved.isEmpty()) hairOrder = saved;
        deviceStatus = note;
        publish();
    }

    private boolean hairRecovery() {
        return device != null && device.kind == QzxyApi.Kind.HAIR_DRYER && recoveryMac.equals(device.mac);
    }

    boolean canResolveHair() { return !closed && !demo && !busy && hairRecovery() && (usage == null || !usage.running); }

    void resolveHair() {
        if (!canResolveHair()) return;
        // The user confirmed this order is over. Clearing the local reminder sends no device command.
        clearRecovery();
        device = null; deviceSession = null; usage = null; hairOrder = "";
        deviceModes = Collections.emptyMap(); modeSelection = "";
        message = "已清除吹风订单提醒，可以继续扫码。";
        publish();
    }

    private void clearRecovery() {
        store.clearActive();
        recoveryMac = "";
    }

    private void washerUncertain() { washerUncertain(""); }

    private void washerUncertain(String note) {
        usage = null;
        recoveryMac = device.mac;
        deviceStatus = "还未确认本次是否成功启动。" + note + " 请查看机器或官方 App 订单，避免重复扣费。";
        publish();
    }

    void resolveWasher() {
        if (closed || demo || busy || device == null || recoveryMac.isEmpty()) return;
        if (device.kind != QzxyApi.Kind.WASHER) return;
        // The user has checked the official order. Reload rather than reusing the old price or selection.
        String mac = recoveryMac;
        clearRecovery();
        lookup(mac);
    }

    private QzxyApi.Usage confirm(QzxyApi.Session account, QzxyApi.Device target, boolean opening) throws Exception {
        int consecutiveIdle = 0;
        long deadline = android.os.SystemClock.elapsedRealtime() + 9000;
        for (int i = 0; i < 5 && android.os.SystemClock.elapsedRealtime() < deadline; i++) {
            Thread.sleep(900);
            try {
                QzxyApi.Usage seen = api.usage(account, target);
                if (opening && seen.own()) return seen;
                if (!opening && seen == QzxyApi.Usage.IDLE) return seen;
                consecutiveIdle = seen == QzxyApi.Usage.IDLE ? consecutiveIdle + 1 : 0;
            } catch (Exception e) {
                if (isExpired(e)) throw e;
                consecutiveIdle = 0;
            }
        }
        // Do not interpret an unanswered request or one idle snapshot as a failed start.
        if (opening && consecutiveIdle >= 3) return QzxyApi.Usage.IDLE;
        return null;
    }

    private void displayUsage(QzxyApi.Usage value, String notice) {
        usage = value;
        unresolvedStart = false;
        if (value.own()) {
            recoveryMac = device.mac;
            store.markActive(session, recoveryMac);
            deviceStatus = device.kind == QzxyApi.Kind.DRINKING ? "正在接水 · 接完后请点击下方按钮。"
                    : "正在用水 · 结束时请点击下方按钮。";
        } else {
            if (value == QzxyApi.Usage.IDLE || !recoveryMac.isEmpty()) {
                store.clearActive();
                recoveryMac = "";
            }
            deviceStatus = value == QzxyApi.Usage.IDLE
                    ? "设备空闲。开启后可能产生费用。" + (device.hold.isEmpty() ? "" : " 预扣 ¥ " + device.hold + "。")
                    : "设备已被占用，请稍后再试。";
        }
        if (!notice.isEmpty()) deviceStatus = notice + " " + deviceStatus;
        publish();
    }

    private void uncertain(QzxyApi.Device target, boolean opening, boolean stopping) {
        usage = null;
        recoveryMac = target.mac;
        unresolvedStart = opening;
        deviceStatus = (stopping ? "尚未确认关水。" : "尚未确认设备是否已开启。")
                + " 请核对现场设备；如果仍在出水，可用官方 App 结束。";
        publish();
    }

    private String deviceAction() {
        if (device == null) return recoveryMac.isEmpty() ? "" : "check";
        if (!device.supported) return "";
        if (device.kind == QzxyApi.Kind.WASHER)
            return usage == QzxyApi.Usage.IDLE && !deviceModes.isEmpty() ? "washerStart" : "check";
        if (device.kind == QzxyApi.Kind.HAIR_DRYER) {
            if (usage != null && usage.own() && usage.running) return "hairStop";
            return QzxyApi.canRequestHairStart(usage, !recoveryMac.isEmpty(), hairOrder)
                    && !deviceModes.isEmpty() ? "hairStart" : "check";
        }
        if (usage == null) return "check";
        return usage.own() ? "stop" : usage == QzxyApi.Usage.IDLE ? "start" : "check";
    }

    private static boolean isExpired(Exception e) { return e instanceof QzxyApi.Rejected && ((QzxyApi.Rejected) e).expired; }

    private static String deviceProblem(Exception e) {
        if (e instanceof QzxyApi.NoProjectAccount) return "账号未关联此设备所属项目，请在趣智校园 App 核对。";
        if (e instanceof QzxyApi.Rejected) {
            int code = ((QzxyApi.Rejected) e).error;
            if (code == 306) return "设备不在线（306）。请在设备旁用趣智校园 App 核对。";
            if (code != 0) return "趣智校园暂无法查询此设备（" + code + "），请重试或打开官方 App。";
        }
        if (e instanceof java.net.SocketTimeoutException) return "设备状态查询超时，可点击重试。";
        if (e instanceof JSONException) return "暂未读到有效设备状态，可重试或打开官方 App。";
        return "暂时无法连接趣智校园，请检查网络后重试。";
    }

    void close() {
        closed = true;
        cancel();
        worker.shutdownNow();
    }

    private void cancel() {
        generation++;
        if (pending != null) pending.cancel(true);
        pending = null;
        busy = false;
    }

    private int begin() {
        busy = true;
        message = "";
        publish();
        return ++generation;
    }

    private void done(int request, Runnable operation) {
        main.post(() -> {
            if (closed || request != generation) return;
            busy = false;
            pending = null;
            operation.run();
        });
    }

    private void fail(int request, String reason) {
        done(request, () -> { message = reason; publish(); });
    }

    private void publish() {
        boolean connected = !demo && session != null;
        try {
            JSONObject card = null;
            if (connected && (device != null || !recoveryMac.isEmpty())) {
                JSONArray choices = new JSONArray();
                String action = deviceAction();
                if ("washerStart".equals(action) || "hairStart".equals(action)) {
                    for (QzxyApi.WasherMode mode : deviceModes.values()) choices.put(mode.json(modeSelection + mode.id));
                }
                String type = device == null ? "" : device.typeLabel() + (device.temperature.isEmpty() ? "" : " · " + device.temperature);
                card = new JSONObject().put("name", device == null ? "上次使用的设备" : device.name)
                        .put("type", type).put("drinking", device != null && device.kind == QzxyApi.Kind.DRINKING)
                        .put("hairDryer", device != null && device.kind == QzxyApi.Kind.HAIR_DRYER)
                        .put("washDry", device != null && device.washDry)
                        .put("status", deviceStatus).put("action", action).put("modes", choices)
                        .put("needsOfficial", device != null && (!device.supported || usage == null
                                || device.kind == QzxyApi.Kind.WASHER && usage == QzxyApi.Usage.IDLE && deviceModes.isEmpty()
                                || device.kind == QzxyApi.Kind.HAIR_DRYER && "check".equals(action)))
                        .put("hairRefresh", "hairStop".equals(action))
                        .put("hairUncertain", canResolveHair())
                        .put("washerUncertain", device != null && device.kind == QzxyApi.Kind.WASHER && !recoveryMac.isEmpty() && !busy);
                if (device != null && device.hasPreviewOnlyModes()) {
                    JSONArray preview = new JSONArray();
                    for (QzxyApi.WasherMode mode : previewModes.values())
                        preview.put(new JSONObject().put("name", mode.label).put("price", mode.price).put("minutes", mode.minutes));
                    card.put("modePreviewLabel", device.kind == QzxyApi.Kind.HAIR_DRYER ? "检查吹风套餐" : "检查烘干套餐")
                        .put("previewModes", preview).put("modePreviewMessage", modePreviewMessage);
                }
            }
            listener.show(new JSONObject().put("mode", demo ? "demo" : "live").put("ready", ready)
                    .put("busy", busy).put("connected", connected).put("message", message)
                    .put("phone", connected ? session.maskedPhone() : "").put("balance", connected ? balance : "")
                    .put("month", selectedMonth).put("months", new JSONArray(java.util.Arrays.asList(months())))
                    .put("canScan", canScan()).put("device", card == null ? JSONObject.NULL : card)
                    .put("rows", connected && selectedMonth.equals(billMonth) && rows != null ? rows : JSONObject.NULL));
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    private static String[] months() {
        TimeZone zone = TimeZone.getTimeZone("Asia/Shanghai");
        Calendar month = Calendar.getInstance(zone);
        month.set(Calendar.DAY_OF_MONTH, 1);
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM", Locale.ROOT);
        format.setTimeZone(zone);
        String[] result = new String[3];
        for (int i = 0; i < result.length; i++, month.add(Calendar.MONTH, -1)) result[i] = format.format(month.getTime());
        return result;
    }
}
