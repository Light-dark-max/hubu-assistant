package com.hubu.energy;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import javax.net.ssl.HttpsURLConnection;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Qzxy protocol subset for balances, device lookup and confirmed device operations. */
final class QzxyApi {
    private static final String HOST = "https://v3-api.china-qzxy.cn";
    private static final String VERSION = "6.5.28";
    private static final String CONFIG_KEYS = "module_list,advertise_type,question_list,service_phone_list,"
            + "banner_list_app,activity_list_app,aliCard_popup_config";
    private static final int RESPONSE_LIMIT = 2 * 1024 * 1024;
    private static final String WASHER_STATUS = "/order/tcpDevice/washer/status";
    private static final String HAIR_STATUS = "/order/tcpDevice/query/downRateResult";
    private static final int VERIFIED_HAIR_TCP = 5;

    enum Kind {
        WATER("用水设备"), DRINKING("饮水机"), WASHER("洗衣机"), HAIR_DRYER("吹风机"),
        TUMBLE_DRYER("烘干机"), UNKNOWN("趣智校园设备");

        final String label;
        Kind(String label) { this.label = label; }
    }

    static final class Rejected extends IOException {
        final boolean expired;
        final int error;
        final boolean business;
        Rejected(boolean expired, int error) { this(expired, error, false); }
        Rejected(boolean expired, int error, boolean business) {
            this.expired = expired; this.error = error; this.business = business;
        }
    }

    static final class Device {
        final String mac, serial, name, hold, project, smallType, temperature, deviceId;
        final Kind kind;
        final boolean supported, bluetooth, haier, washDry;
        Device(String mac, JSONObject value, Session session) throws JSONException {
            this.mac = mac;
            serial = string(value, "snCode");
            String label = string(value, "deviceName").trim();
            String category = string(value, "bigTypeName");
            String subtype = string(value, "smallTypeName");
            String typeText = category + " " + subtype + " " + label;
            kind = deviceKind(value.optInt("bigTypeId"), typeText);
            washDry = kind == Kind.WASHER && (typeText.contains("洗烘") || typeText.contains("洗干一体"));
            name = label.isEmpty() ? typeLabel() : limit(label, 160);
            String foundTemperature = waterTemperature(subtype);
            temperature = kind != Kind.DRINKING ? "" : foundTemperature.isEmpty() ? waterTemperature(label) : foundTemperature;
            hold = money(value, "withholdMoney");
            smallType = string(value, "smallTypeId");
            deviceId = string(value, "deviceId");
            haier = value.optInt("devTypeStatus") == 7;
            if (!serial.matches("[a-zA-Z0-9_:-]{1,64}")
                    || (!mac.equals(canonicalMac(string(value, "macAddress"))) && !mac.equals(canonicalMac(string(value, "realMac")))))
                throw new JSONException("Unverified device");
            String declaredProject = string(value, "projectId");
            // Legacy shower records may omit the project. Do not guess a wallet for drinking water or laundry.
            project = kind == Kind.WATER && (declaredProject.isEmpty() || "0".equals(declaredProject))
                    ? session.project : declaredProject;
            bluetooth = value.optBoolean("isBle") || value.optInt("isBle") == 1;
            supported = !bluetooth && Session.id(project)
                    && (isWater() || canReadModes() && (kind == Kind.WASHER
                    || kind == Kind.HAIR_DRYER && value.optInt("communicationTypeId") == VERIFIED_HAIR_TCP));
        }

        boolean isWater() { return kind == Kind.WATER || kind == Kind.DRINKING; }
        boolean canReadModes() { return Session.id(project) && smallType.matches("[1-9][0-9]{0,9}"); }
        boolean hasPreviewOnlyModes() { return kind == Kind.HAIR_DRYER && !supported || kind == Kind.TUMBLE_DRYER; }
        String typeLabel() { return washDry ? "洗烘一体机" : kind.label; }
        String unsupportedReason() {
            if (bluetooth) return "这台设备需要蓝牙直连，请用趣智校园 App 扫码。";
            if (kind == Kind.TUMBLE_DRYER || kind == Kind.UNKNOWN)
                return "暂不支持在助手里开启这类设备，请打开趣智校园 App 重新扫码。";
            if (kind == Kind.HAIR_DRYER && canReadModes())
                return "暂不支持在助手里启动这台吹风机，请打开趣智校园 App 扫码。";
            return "设备资料不完整，无法确认所属项目或型号，请用趣智校园 App 扫码。";
        }
    }

    private static Kind deviceKind(int type, String name) {
        if (name.contains("吹风") || name.contains("干发") || name.contains("风筒")) return Kind.HAIR_DRYER;
        if (type == 7) return Kind.TUMBLE_DRYER;
        if (type == 6) return Kind.WASHER;
        if (type == 5) return Kind.DRINKING;
        if (name.contains("洗衣") || name.contains("洗烘") || name.contains("洗干一体")) return Kind.WASHER;
        if (name.contains("烘干机") || name.contains("干衣机")) return Kind.TUMBLE_DRYER;
        if (name.contains("饮水") || name.contains("直饮") || name.contains("开水机") || name.contains("开水器")
                || name.contains("冷水") || name.contains("打水")) return Kind.DRINKING;
        if (name.contains("淋浴") || name.contains("洗澡") || name.contains("热水") || name.contains("洗手台")) return Kind.WATER;
        return Kind.UNKNOWN;
    }

    private static String waterTemperature(String label) {
        if (label.contains("温水")) return "温水";
        if (label.contains("冷水") || label.contains("凉水")) return "冷水";
        if (label.contains("热水") || label.contains("开水")) return "热水";
        return "";
    }

    static final class Usage {
        static final Usage IDLE = new Usage("idle", "");
        static final Usage OCCUPIED = new Usage("occupied", "");
        static final Usage AWAITING_RESULT = new Usage("awaiting_result", "");
        final String state, order, stage;
        final boolean running;
        Usage(String state, String order) { this(state, order, ""); }
        Usage(String state, String order, String stage) { this(state, order, stage, "own".equals(state)); }
        Usage(String state, String order, String stage, boolean running) {
            this.state = state; this.order = order; this.stage = stage; this.running = running;
        }
        boolean own() { return "own".equals(state); }
    }

    static final class Session {
        final String phone, code, user, account, project;
        Session(String phone, String code, String user, String account, String project) throws JSONException {
            if (!phone.matches("1[0-9]{10}") || code.isEmpty() || code.length() > 1024
                    || !id(user) || !id(account) || !id(project)) throw new JSONException("Invalid session");
            this.phone = phone; this.code = code; this.user = user; this.account = account; this.project = project;
        }
        static Session fromLogin(String phone, JSONObject data) throws JSONException {
            JSONObject a = data.getJSONObject("userAccount");
            return new Session(phone, string(data, "loginCode"), string(data, "userId"),
                    string(a, "accountId"), string(a, "projectId"));
        }
        private static boolean id(String value) { return value.matches("[1-9][0-9]{0,19}"); }
        String maskedPhone() { return phone.substring(0, 3) + "****" + phone.substring(7); }
    }

    Session login(String phone, String password) throws Exception {
        Map<String, String> fields = baseFields(phone);
        fields.put("password", passwordField(password));
        fields.put("type", "0");
        return Session.fromLogin(phone, (JSONObject) request("/user/login", fields, null, true));
    }

    String wallet(Session session) throws Exception {
        return walletMoney((JSONObject) request("/account/wallet", auth(session), session, false));
    }

    // Read the account's existing keypad code. Generating or enabling a code is a separate account action.
    String dryerCode(Session session) throws Exception {
        Object result = request("/account/useCode/new", auth(session), session, false);
        if (result == JSONObject.NULL) return "";
        if (!(result instanceof JSONObject)) throw new JSONException("Invalid use-code response");
        return activeKeypadCode((JSONObject) result);
    }

    static String activeKeypadCode(JSONObject result) {
        Object code = result.opt("useCode");
        return "1".equals(string(result, "useCodeStatus")) && code instanceof String && ((String) code).matches("[0-9]{8}")
                ? (String) code : "";
    }

    JSONArray bills(Session session, String month) throws Exception {
        if (!month.matches("[0-9]{4}-(0[1-9]|1[0-2])")) throw new IllegalArgumentException();
        Map<String, String> fields = auth(session);
        fields.put("month", month);
        fields.put("billRequestType", "2");
        return billRows((JSONArray) request("/order/query/account/bill/list", fields, session, false));
    }

    static String canonicalMac(String value) {
        String id = value.trim().toUpperCase(Locale.ROOT);
        return id.matches("[A-F0-9]{12}|[A-F0-9]{2}([:-])[A-F0-9]{2}(\\1[A-F0-9]{2}){4}")
                ? id.replace(":", "").replace("-", "") : "";
    }

    static String deviceMac(String raw) {
        if (raw == null || raw.length() > 512) return "";
        raw = raw.trim();
        int first = raw.indexOf(',');
        if (first < 0 || !raw.substring(0, first).trim().matches("(?i)KLCXKJ(?:-[A-Z0-9_-]{1,40})?")) return "";
        int comma = raw.lastIndexOf(',');
        return comma < 0 ? "" : canonicalMac(raw.substring(comma + 1));
    }

    Device device(Session session, String mac) throws Exception {
        if (!mac.matches("[A-F0-9]{12}")) throw new IllegalArgumentException();
        Map<String, String> fields = auth(session);
        fields.put("macAddress", mac);
        Object value = request("/device/info/mac", fields, session, false);
        if (value == JSONObject.NULL) {
            fields.put("macAddress", mac.replaceAll("(.{2})(?!$)", "$1:"));
            value = request("/device/info/mac", fields, session, false);
        }
        return new Device(mac, (JSONObject) value, session);
    }

    static Usage usageResult(int status, JSONObject response, String serial) throws Exception {
        if (status != 200) { payload(status, response, false); throw new IOException("Unexpected status"); }
        if (response == null) throw new IOException("Missing status");
        boolean occupied = response.optInt("errorCode") == 307;
        Object value = occupied ? response.opt("data") : payload(status, response, false);
        // A successful status response can have data:null or omit the nullable order fields.
        if (value == JSONObject.NULL) return occupied ? Usage.OCCUPIED : Usage.IDLE;
        if (!(value instanceof JSONObject)) {
            if (occupied) return Usage.OCCUPIED;
            throw new JSONException("Malformed usage result");
        }
        JSONObject body = (JSONObject) value;
        String reported = string(body, "snCode");
        if (reported.isEmpty()) reported = string(body, "deviceSnCode");
        if (!reported.isEmpty() && !serial.equalsIgnoreCase(reported)) throw new JSONException("Wrong device status");
        String order = string(body, "orderNo");
        if (order.matches("[0-9]{1,40}") && Boolean.TRUE.equals(body.opt("isOwner"))) return new Usage("own", order);
        if (occupied || !order.isEmpty()) return Usage.OCCUPIED;
        if (body.isNull("orderNo") || "".equals(body.opt("orderNo"))) return Usage.IDLE;
        throw new JSONException("Malformed order");
    }

    Usage usage(Session session, Device device) throws Exception {
        if (device.kind == Kind.WASHER) return washerUsage(session, device, "");
        if (!device.isWater()) throw new IllegalArgumentException();
        Map<String, String> fields = orderFields(session, device);
        fields.put("xfModel", "0");
        return (Usage) exchange("/order/tcpDevice/query/rateOrder/using", fields, session, true,
                (status, body) -> usageResult(status, body, device.serial));
    }

    static final class WasherMode {
        final String id, label, price, minutes;
        WasherMode(String id, String label, String price, String minutes) {
            this.id = id; this.label = label; this.price = price; this.minutes = minutes;
        }
        JSONObject json(String selection) throws JSONException {
            return new JSONObject().put("id", selection).put("name", label).put("price", price).put("minutes", minutes)
                    .put("includesDrying", includesDrying());
        }
        boolean includesDrying() { return label.contains("洗烘") || label.contains("洗干") || label.contains("烘干") || label.contains("单烘"); }
    }

    static Map<String, WasherMode> washerModeList(JSONArray result, Device device) {
        Map<String, WasherMode> modes = new LinkedHashMap<>();
        java.util.Set<String> ambiguous = new java.util.HashSet<>();
        for (int i = 0; i < result.length() && i < 1000; i++) {
            JSONObject item = result.optJSONObject(i);
            if (item == null || (!item.isNull("positionId") && !"0".equals(string(item, "positionId")))) continue;
            String modeProject = string(item, "projectId"), modeType = string(item, "smallTypeId");
            if (!modeProject.isEmpty() && !"0".equals(modeProject) && !device.project.equals(modeProject)
                    || !modeType.isEmpty() && !"0".equals(modeType) && !device.smallType.equals(modeType)) continue;
            boolean hair = device.kind == Kind.HAIR_DRYER;
            String id = hair ? string(item, "modeId") : first(item, "typeId", "modeId");
            String label = (hair ? first(item, "modeName", "typeName") : first(item, "typeName", "modeName")).trim();
            if (!id.matches("[1-9][0-9]{0,9}") || label.isEmpty() || ambiguous.contains(id)) continue;
            String amount = money(item, "modeMoneyYuan");
            if (amount.isEmpty()) {
                String milli = hair ? string(item, "modeMoney") : first(item, "money", "modeMoney");
                if (milli.matches("[0-9]{1,12}")) amount = formatMoney(new BigDecimal(milli).movePointLeft(3));
            }
            // Require a server-supplied price before offering a paid start.
            if (amount.isEmpty() || amount.startsWith("-")) continue;
            String minutes = string(item, "modeTimeMinute");
            if (!minutes.matches("[1-9][0-9]{0,5}(\\.[0-9]{1,3})?")) {
                String seconds = hair ? string(item, "modeTimeQuantity") : first(item, "times", "modeTimeQuantity");
                minutes = seconds.matches("[1-9][0-9]{0,7}") ? Long.toString((Long.parseLong(seconds) + 59) / 60) : "";
            }
            WasherMode mode = new WasherMode(id, limit(label, 80), amount, minutes);
            WasherMode previous = modes.get(id);
            if (previous == null) modes.put(id, mode);
            else if (!previous.label.equals(mode.label) || !previous.price.equals(mode.price) || !previous.minutes.equals(mode.minutes)) {
                modes.remove(id);
                ambiguous.add(id);
            }
        }
        return Collections.unmodifiableMap(modes);
    }

    Map<String, WasherMode> washerModes(Session session, Device device) throws Exception {
        if (device.kind != Kind.WASHER || !device.supported) throw new IllegalArgumentException();
        return readDeviceModes(session, device);
    }

    Map<String, WasherMode> previewDeviceModes(Session session, Device device) throws Exception {
        if (!device.hasPreviewOnlyModes()) throw new IllegalArgumentException();
        return readDeviceModes(session, device);
    }

    Map<String, WasherMode> hairModes(Session session, Device device) throws Exception {
        if (device.kind != Kind.HAIR_DRYER || !device.supported) throw new IllegalArgumentException();
        return readDeviceModes(session, device);
    }

    private Map<String, WasherMode> readDeviceModes(Session session, Device device) throws Exception {
        if (!session.project.equals(device.project) || !device.canReadModes()) throw new IllegalArgumentException();
        Map<String, String> fields = auth(session);
        fields.put("smallTypeId", device.smallType);
        if (device.kind == Kind.HAIR_DRYER && Session.id(device.deviceId)) fields.put("deviceId", device.deviceId);
        Object raw = request("/device/mode/list", fields, session, false);
        if (raw == JSONObject.NULL) return Collections.emptyMap();
        if (!(raw instanceof JSONArray)) throw new JSONException("Invalid mode list");
        return washerModeList((JSONArray) raw, device);
    }

    static Usage washerUsageResult(int status, JSONObject response, String serial, String startedOrder) throws Exception {
        if (status != 200 || response == null) { payload(status, response, false); throw new IOException("Missing washer status"); }
        boolean occupied = response.optInt("errorCode") == 307;
        Object raw = occupied ? response.opt("data") : payload(status, response, false);
        if (raw == JSONObject.NULL) return occupied ? Usage.OCCUPIED : Usage.IDLE;
        if (!(raw instanceof JSONObject)) {
            if (occupied) return Usage.OCCUPIED;
            throw new JSONException("Invalid washer status");
        }
        JSONObject data = (JSONObject) raw;
        String reported = first(data, "snCode", "deviceSnCode");
        if (!reported.isEmpty() && !serial.equalsIgnoreCase(reported)) throw new JSONException("Wrong washer status");
        String order = washerOrder(data);
        String stage = first(data, "liquidOrderStatusDisplay", "modelName", "modeName").trim();
        boolean active = !order.isEmpty() || !stage.isEmpty() || data.optInt("liquidOrderStatus") != 0 || data.optInt("time") > 0;
        if (occupied || active) {
            Object owner = data.opt("isOwner");
            boolean own = Boolean.TRUE.equals(owner) && active
                    || !Boolean.FALSE.equals(owner) && !startedOrder.isEmpty() && startedOrder.equals(order);
            return own ? new Usage("own", order, limit(stage, 80)) : Usage.OCCUPIED;
        }
        if (Boolean.FALSE.equals(data.opt("isOwner"))) return Usage.OCCUPIED;
        String rawOrder = first(data, "timeIds", "liquidOrderNo");
        if ((!rawOrder.isEmpty() && !"0".equals(rawOrder)) || hasInvalidField(data, "timeIds")
                || hasInvalidField(data, "liquidOrderNo")) throw new JSONException("Invalid washer order");
        return Usage.IDLE;
    }

    private static String washerOrder(JSONObject data) {
        for (String field : new String[]{"timeIds", "liquidOrderNo"}) {
            String order = string(data, field);
            if (order.matches("[a-zA-Z0-9_:-]{1,80}") && !"0".equals(order)) return order;
        }
        return "";
    }

    Usage washerUsage(Session session, Device device, String startedOrder) throws Exception {
        return (Usage) exchange(WASHER_STATUS, washerFields(session, device), session, true,
                (status, body) -> washerUsageResult(status, body, device.serial, startedOrder));
    }

    String startWasher(Session session, Device device, WasherMode mode) throws Exception {
        Map<String, String> fields = washerFields(session, device);
        fields.put("xfModel", mode.id);
        Object value = request("/order/tcpDevice/downRate/modeOrder", fields, session, true);
        if (!(value instanceof JSONObject)) return "";
        JSONObject data = (JSONObject) value;
        if (Boolean.FALSE.equals(data.opt("isOwner"))) return "";
        return washerOrder(data);
    }

    private static Map<String, String> washerFields(Session session, Device device) {
        if (device.kind != Kind.WASHER) throw new IllegalArgumentException();
        Map<String, String> fields = orderFields(session, device);
        fields.put("isHaier", device.haier ? "1" : "0");
        return fields;
    }

    static boolean hairOrderId(String order) { return order.matches("[1-9][0-9]{0,39}"); }

    static Usage hairUsageResult(int status, JSONObject response, String serial, String account, String knownOrder,
                                 WasherMode startingMode) throws Exception {
        if (status == 200 && response != null && response.optInt("errorCode") == 307) return Usage.OCCUPIED;
        if (status == 200 && response != null && response.optInt("errorCode") == 1 && response.isNull("data")) {
            String reason = first(response, "errorMessage", "msg");
            if (reason.contains("网络通讯慢") || reason.contains("网络通信慢")) return Usage.AWAITING_RESULT;
        }
        Object raw = payload(status, response, false);
        if (raw == JSONObject.NULL) return Usage.IDLE;
        if (!(raw instanceof JSONObject)) throw new JSONException("Invalid hair dryer status");
        JSONObject data = (JSONObject) raw;
        String reported = first(data, "deviceSnCode", "snCode");
        if (!reported.isEmpty() && !serial.equalsIgnoreCase(reported)) throw new JSONException("Wrong hair dryer status");
        String order = string(data, "orderNo");
        if (hasInvalidField(data, "orderNo")) throw new JSONException("Invalid hair dryer order");
        Object owner = data.opt("isOwner");
        String orderAccount = first(data, "accountId", "orderAccountId");
        if (Boolean.FALSE.equals(owner) || !orderAccount.isEmpty() && !account.equals(orderAccount)) return Usage.OCCUPIED;
        if (order.isEmpty() || "0".equals(order)) {
            if (data.optInt("state", -1) == 1) throw new JSONException("Running without order");
            return Usage.IDLE;
        }
        if (!hairOrderId(order)) throw new JSONException("Invalid hair dryer order");
        String mode = string(data, "xfModelName").trim();
        // The tested successful response may lack owner fields. Infer a match only after a confirmed start on this device.
        boolean fromThisStart = startingMode != null && !reported.isEmpty() && startingMode.label.equals(mode);
        if ((!knownOrder.isEmpty() && !knownOrder.equals(order))
                || (!Boolean.TRUE.equals(owner) && !account.equals(orderAccount) && !knownOrder.equals(order) && !fromThisStart))
            return Usage.OCCUPIED;
        boolean running = data.optInt("state", -1) == 1 && data.optInt("result", -1) == 0;
        return new Usage("own", order, running ? limit(mode, 80) : "", running);
    }

    static boolean canRequestHairStart(Usage lastResult, boolean recovering, String knownOrder) {
        // downRateResult may have no result before a fresh order. This is never proof that an earlier order ended.
        return !recovering && knownOrder.isEmpty() && (lastResult == Usage.IDLE || lastResult == Usage.AWAITING_RESULT);
    }

    Usage hairUsage(Session session, Device device, String knownOrder, WasherMode startingMode) throws Exception {
        return (Usage) exchange(HAIR_STATUS, hairFields(session, device), session, true,
                (status, response) -> hairUsageResult(status, response, device.serial, session.account, knownOrder, startingMode));
    }

    void startHair(Session session, Device device, WasherMode mode) throws Exception {
        if (!mode.id.matches("[1-9][0-9]{0,9}")) throw new IllegalArgumentException();
        Map<String, String> fields = hairFields(session, device);
        fields.put("xfModel", mode.id);
        request("/order/tcpDevice/downRate/modeOrder", fields, session, true);
    }

    void stopHair(Session session, Device device, Usage usage) throws Exception {
        if (!usage.own() || !hairOrderId(usage.order)) throw new IllegalArgumentException();
        Map<String, String> fields = hairFields(session, device);
        fields.put("orderNo", usage.order);
        request("/order/tcpDevice/closeOrder", fields, session, true);
    }

    String hairSettlement(Session session, Device device, String order) throws Exception {
        if (!hairOrderId(order)) throw new IllegalArgumentException();
        Map<String, String> fields = hairFields(session, device);
        fields.put("orderNo", order);
        return hairSettlementAmount(request("/order/consumeOrder/result/query", fields, session, true),
                device.serial, session.account, order);
    }

    static String hairSettlementAmount(Object raw, String serial, String account, String order) throws JSONException {
        if (raw == JSONObject.NULL) return "";
        if (!(raw instanceof JSONObject)) throw new JSONException("Invalid settlement");
        JSONObject data = (JSONObject) raw;
        String reported = first(data, "deviceSnCode", "snCode");
        String owner = string(data, "orderAccountId");
        if (!order.equals(string(data, "orderNo")) || !serial.equalsIgnoreCase(reported)
                || !owner.isEmpty() && !account.equals(owner))
            throw new JSONException("Wrong settlement order");
        if (!string(data, "consumeTime").matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}")) return "";
        String milli = string(data, "consumeMoney");
        return milli.matches("[0-9]{1,12}") ? formatMoney(new BigDecimal(milli).movePointLeft(3)) : "";
    }

    private static Map<String, String> hairFields(Session session, Device device) {
        if (device.kind != Kind.HAIR_DRYER) throw new IllegalArgumentException();
        return orderFields(session, device);
    }

    Session deviceAccount(Session session, Device device) throws Exception {
        if (session.project.equals(device.project)) return session;
        Object raw = request("/user/project/list", auth(session), session, false);
        String account = raw instanceof JSONArray ? linkedAccount((JSONArray) raw, session.user, device.project) : "";
        if (account.isEmpty()) throw new NoProjectAccount();
        return new Session(session.phone, session.code, session.user, account, device.project);
    }

    static final class NoProjectAccount extends IOException { }

    static String linkedAccount(JSONArray items, String user, String project) {
        String result = "";
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || !project.equals(string(item, "projectId"))) continue;
            String owner = string(item, "userId"), account = string(item, "accountId");
            if ((!owner.isEmpty() && !"0".equals(owner) && !user.equals(owner)) || !Session.id(account)) continue;
            if (!result.isEmpty() && !result.equals(account)) return "";
            result = account;
        }
        return result;
    }

    void start(Session session, Device device) throws Exception {
        if (!device.isWater()) throw new IllegalArgumentException();
        Map<String, String> fields = orderFields(session, device);
        fields.put("xfModel", "0");
        request("/order/tcpDevice/downRate/rateOrder", fields, session, true);
    }

    void stop(Session session, Device device, Usage usage) throws Exception {
        if (!device.isWater() || !usage.own()) throw new IllegalArgumentException();
        Map<String, String> fields = orderFields(session, device);
        fields.put("orderNo", usage.order);
        request("/order/tcpDevice/closeOrder", fields, session, true);
    }

    private static Map<String, String> orderFields(Session session, Device device) {
        if (!device.supported || !session.project.equals(device.project)) throw new IllegalArgumentException();
        Map<String, String> fields = auth(session);
        fields.put("snCode", device.serial);
        return fields;
    }

    static String passwordField(String password) throws Exception {
        byte[] bytes = password.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(bytes);
            try {
                StringBuilder tail = new StringBuilder(10);
                for (int i = digest.length - 5; i < digest.length; i++)
                    tail.append(String.format(Locale.ROOT, "%02X", digest[i] & 0xff));
                return tail.toString();
            } finally { Arrays.fill(digest, (byte) 0); }
        } finally { Arrays.fill(bytes, (byte) 0); }
    }

    static String walletMoney(JSONObject wallet) throws JSONException {
        String total = money(wallet, "money");
        if (total.isEmpty()) throw new JSONException("Missing wallet balance");
        return total;
    }

    static JSONArray billRows(JSONArray list) throws JSONException {
        JSONArray rows = new JSONArray();
        for (int i = 0; i < list.length(); i++) {
            JSONObject entry = list.optJSONObject(i);
            if (entry == null || !entry.isNull("rechargeBillDTO") || !entry.isNull("refundBillDTO")
                    || !entry.isNull("monthCardBillDTO") || !entry.isNull("laundryBillDTO")) continue;
            JSONObject bill = entry.optJSONObject("consumeBillDTO");
            if (bill == null) continue;
            String name = string(bill, "description").trim();
            String date = string(bill, "consumeDate").trim();
            String amount = money(bill, "consumeMoney");
            if (date.isEmpty() && amount.isEmpty() && name.isEmpty()) continue;
            rows.put(new JSONObject().put("name", name.isEmpty() ? "用水消费" : limit(name, 160))
                    .put("date", limit(date, 50)).put("amount", amount));
        }
        return rows;
    }

    private static String limit(String value, int max) { return value.substring(0, Math.min(value.length(), max)); }

    private static String string(JSONObject data, String key) {
        Object value = data.opt(key);
        return value instanceof String || value instanceof Number ? value.toString() : "";
    }

    private static String first(JSONObject data, String... keys) {
        for (String key : keys) {
            String value = string(data, key);
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static boolean hasInvalidField(JSONObject data, String key) {
        Object value = data.opt(key);
        return !data.isNull(key) && !(value instanceof String || value instanceof Number);
    }

    private static String money(JSONObject data, String key) {
        String value = string(data, key).trim();
        if (!value.matches("-?[0-9]{1,15}(\\.[0-9]{1,8})?")) return "";
        return formatMoney(new BigDecimal(value));
    }

    private static String formatMoney(BigDecimal amount) {
        BigDecimal n = amount.stripTrailingZeros();
        return (n.scale() < 2 ? n.setScale(2) : n).toPlainString();
    }

    private static Map<String, String> baseFields(String phone) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("telephone", phone);
        fields.put("phoneSystem", "android");
        fields.put("version", VERSION);
        return fields;
    }

    private static Map<String, String> auth(Session session) {
        Map<String, String> fields = baseFields(session.phone);
        fields.put("telPhone", session.phone);
        fields.put("loginCode", session.code);
        fields.put("userId", session.user);
        fields.put("accountId", session.account);
        fields.put("projectId", session.project);
        return fields;
    }

    static Object payload(int status, JSONObject response, boolean login) throws Exception {
        if (!login && (status == 401 || status == 403)) throw new Rejected(true, status);
        if (status >= 400 && status < 500) throw new Rejected(false, status);
        if (status != 200 || response == null) throw new IOException("Unexpected response");
        int error = response.optInt("errorCode", 0);
        if (!response.optBoolean("success", false) || error != 0) {
            String message = (string(response, "errorMessage") + " " + string(response, "msg")).toLowerCase(Locale.ROOT);
            throw new Rejected(!login && (error == 8 || error == 401 || error == 403 || message.contains("未登录")
                    || message.contains("重新登录") || message.contains("登录失效")
                    || message.contains("登录过期") || message.contains("token")), error, true);
        }
        return response.get("data");
    }

    private interface Decoder { Object decode(int status, JSONObject body) throws Exception; }

    private Object request(String path, Map<String, String> fields, Session session, boolean post) throws Exception {
        return exchange(path, fields, session, post, (status, body) -> payload(status, body, session == null));
    }

    private Object exchange(String path, Map<String, String> fields, Session session, boolean post, Decoder decoder) throws Exception {
        StringBuilder query = new StringBuilder();
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            if (query.length() != 0) query.append('&');
            query.append(entry.getKey()).append('=').append(URLEncoder.encode(entry.getValue(), "UTF-8"));
        }
        HttpsURLConnection conn = (HttpsURLConnection) new URL(HOST + path + (post ? "" : "?" + query)).openConnection();
        try {
            int timeout = path.endsWith("/using") || WASHER_STATUS.equals(path) || HAIR_STATUS.equals(path) ? 5000 : 9000;
            conn.setConnectTimeout(timeout);
            conn.setReadTimeout(timeout);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Cache-Control", "no-store");
            if (session != null) {
                conn.setRequestProperty("Config-Project", session.project);
                conn.setRequestProperty("Config-Keys", CONFIG_KEYS);
            }
            if (post) {
                byte[] body = query.toString().getBytes(StandardCharsets.UTF_8);
                try {
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                    conn.setFixedLengthStreamingMode(body.length);
                    try (OutputStream out = conn.getOutputStream()) { out.write(body); }
                } finally { Arrays.fill(body, (byte) 0); }
            }
            int status = conn.getResponseCode();
            if (status != 200) return decoder.decode(status, null);
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (out.size() + read > RESPONSE_LIMIT) throw new IOException("Response too large");
                    out.write(buffer, 0, read);
                }
                return decoder.decode(status, new JSONObject(out.toString("UTF-8")));
            }
        } finally { conn.disconnect(); }
    }
}
