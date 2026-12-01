package com.hubu.energy;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.qrcode.QRCodeWriter;

public final class QzxyTest {
    static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        String code = "KLCXKJ-Water,example,a0:b1:c2:d3:e4:f5";
        BitMatrix matrix = new QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 240, 240);
        int[] pixels = new int[240 * 240];
        for (int y = 0; y < 240; y++) for (int x = 0; x < 240; x++) pixels[y * 240 + x] = matrix.get(x, y) ? 0xff000000 : 0xffffffff;
        String scanned = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(240, 240, pixels)))).getText();
        check(QzxyApi.deviceMac(scanned).equals("A0B1C2D3E4F5"), "decode actual QR image");
        check(QzxyApi.deviceMac("https://example.org,A0B1C2D3E4F5").isEmpty(), "ignore unrelated QR");
        check(QzxyApi.deviceMac("KLCXKJ-Water;A0B1C2D3E4F5").isEmpty(), "require structured device QR");
        check(QzxyApi.deviceMac("KLCXKJ-Washer,M,a0-b1-c2-d3-e4-f5").equals("A0B1C2D3E4F5"), "allow vendor codes beyond water");
        check(QzxyApi.deviceMac("https://example.org/KLCXKJ-Water,A0B1C2D3E4F5").isEmpty(), "do not accept an unrelated URL with a vendor marker");
        check(QzxyApi.passwordField("password").equals("DEB882CF99"), "password field format");
        check(QzxyApi.walletMoney(new JSONObject("{\"money\":\"0.000\"}")).equals("0.00"), "zero balance is valid");
        JSONObject keypad = new JSONObject().put("useCode", "00123456").put("useCodeStatus", 1);
        check(QzxyApi.activeKeypadCode(keypad).equals("00123456"), "preserve active code leading zeroes");
        check(QzxyApi.activeKeypadCode(keypad.put("useCodeStatus", 0)).isEmpty(), "withhold disabled code");
        check(QzxyApi.activeKeypadCode(keypad.put("useCodeStatus", 1).put("useCode", "123456")).isEmpty(), "withhold incomplete code");
        JSONArray records = QzxyApi.billRows(new JSONArray("[{\"consumeBillDTO\":{\"description\":\"设备\",\"consumeMoney\":\"0.085\"}},{\"rechargeBillDTO\":{},\"consumeBillDTO\":{\"consumeMoney\":\"12.00\"}}]"));
        check(records.length() == 1 && records.getJSONObject(0).getString("amount").equals("0.085"), "keep bill precision and skip recharges");

        QzxyApi.Session session = new QzxyApi.Session("13800001111", "sample-code", "1", "2", "3");
        JSONObject identity = new JSONObject().put("macAddress", "A0:B1:C2:D3:E4:F5").put("snCode", "A0B1C2D3E4F5")
                .put("deviceName", "热水器-示例宿舍").put("projectId", 3);
        check(new QzxyApi.Device("A0B1C2D3E4F5", identity, session).supported, "matching project");
        QzxyApi.Device linked = new QzxyApi.Device("A0B1C2D3E4F5", identity.put("projectId", 4), session);
        check(linked.project.equals("4"), "explicit device project retained");
        JSONArray linkedProjects = new JSONArray("[{\"userId\":99,\"projectId\":4,\"accountId\":20},{\"userId\":1,\"projectId\":4,\"accountId\":21}]");
        check(QzxyApi.linkedAccount(linkedProjects, "1", linked.project).equals("21"), "use the matching project and account owner");
        linkedProjects.put(new JSONObject().put("projectId", 4).put("accountId", 22));
        check(QzxyApi.linkedAccount(linkedProjects, "1", linked.project).isEmpty(), "do not guess when project has multiple account IDs");
        check(!new QzxyApi.Device("A0B1C2D3E4F5", identity.put("projectId", 3).put("isBle", true), session).supported, "Bluetooth device blocked from cloud controls");
        try { new QzxyApi.Device("FFB1C2D3E4F5", identity, session); throw new AssertionError("mismatched MAC accepted"); }
        catch (JSONException expected) { }
        identity.remove("projectId");
        identity.put("isBle", false);
        check(new QzxyApi.Device("A0B1C2D3E4F5", identity, session).supported, "legacy shower works without project");
        identity.put("bigTypeId", 5).put("deviceName", "饮水机-示例宿舍").put("smallTypeName", "温水");
        check(!new QzxyApi.Device("A0B1C2D3E4F5", identity, session).supported, "do not guess drinking-water project");
        QzxyApi.Device drink = new QzxyApi.Device("A0B1C2D3E4F5", identity.put("projectId", 4), session);
        check(drink.supported && drink.isWater() && drink.kind == QzxyApi.Kind.DRINKING && drink.temperature.equals("温水"), "route drinking water and label reported temperature");
        QzxyApi.Device hair = new QzxyApi.Device("A0B1C2D3E4F5", identity.put("bigTypeId", 7).put("deviceName", "吹风机-示例宿舍"), session);
        check(hair.kind == QzxyApi.Kind.HAIR_DRYER && !hair.supported, "hair dryers show a fallback");
        JSONObject hairIdentity = new JSONObject(identity.toString()).put("smallTypeId", 58);
        QzxyApi.Device hairUnknownTransport = new QzxyApi.Device("A0B1C2D3E4F5", hairIdentity, session);
        check(hairUnknownTransport.canReadModes() && !hairUnknownTransport.supported, "unknown transport is preview only");
        QzxyApi.Device hairWithModel = new QzxyApi.Device("A0B1C2D3E4F5", hairIdentity.put("communicationTypeId", 5), session);
        check(hairWithModel.supported && !hairWithModel.hasPreviewOnlyModes(), "verified network type can start in app");
        check(!new QzxyApi.Device("A0B1C2D3E4F5", new JSONObject(hairIdentity.toString()).put("isBle", true), session).supported,
                "Bluetooth flag still blocks network start");
        check(!new QzxyApi.Device("A0B1C2D3E4F5", new JSONObject(hairIdentity.toString()).put("projectId", 0), session).supported,
                "never guess the wallet project");
        QzxyApi.Session projectFour = new QzxyApi.Session("13800001111", "sample-code", "1", "21", "4");
        try { new QzxyApi().hairModes(session, hairWithModel); throw new AssertionError("modes accepted an unrelated project"); }
        catch (IllegalArgumentException expected) { }
        java.util.Map<String, QzxyApi.WasherMode> hairModes = QzxyApi.washerModeList(new JSONArray()
                .put(new JSONObject().put("id", 993).put("typeId", 58).put("modeId", 29).put("modeName", "电吹风模式一")
                        .put("modeMoney", 100).put("modeTimeQuantity", 60))
                .put(new JSONObject().put("id", 998).put("typeId", 58).put("modeName", "无套餐编号").put("modeMoney", 100)), hairWithModel);
        QzxyApi.WasherMode hairMode = hairModes.get("29");
        check(hairModes.size() == 1 && hairMode != null && hairMode.price.equals("0.10") && hairMode.minutes.equals("1"),
                "use modeId, not the record or type ID, and convert the server's units");
        String hairSerial = hairWithModel.serial, testOrder = "90200000001";
        JSONObject hairStatusData = new JSONObject().put("orderNo", testOrder).put("deviceSnCode", hairSerial)
                .put("xfModelName", "电吹风模式一").put("state", 1).put("result", 0);
        JSONObject hairStatus = new JSONObject().put("success", true).put("data", hairStatusData);
        String testAccount = projectFour.account;
        check(QzxyApi.hairUsageResult(200, hairStatus, hairSerial, testAccount, "", null) == QzxyApi.Usage.OCCUPIED, "do not claim a pre-existing order");
        QzxyApi.Usage startedHair = QzxyApi.hairUsageResult(200, hairStatus, hairSerial, testAccount, "", hairMode);
        check(startedHair.own() && startedHair.running && startedHair.order.equals(testOrder), "post-start status matches device and selected mode");
        check(QzxyApi.hairUsageResult(200, hairStatus, hairSerial, testAccount, testOrder, null).running, "restore the same order");
        check(QzxyApi.hairUsageResult(200, hairStatus, hairSerial, testAccount, "3", hairMode) == QzxyApi.Usage.OCCUPIED, "reject a replacement order");
        hairStatusData.put("isOwner", false);
        check(QzxyApi.hairUsageResult(200, hairStatus, hairSerial, testAccount, testOrder, hairMode) == QzxyApi.Usage.OCCUPIED, "respect explicit non-ownership");
        hairStatusData.remove("isOwner");
        hairStatusData.put("accountId", 900);
        check(QzxyApi.hairUsageResult(200, hairStatus, hairSerial, testAccount, "", hairMode) == QzxyApi.Usage.OCCUPIED,
                "matching device and mode cannot claim an order for another account");
        hairStatusData.remove("accountId");
        hairStatusData.put("result", 1);
        check(!QzxyApi.hairUsageResult(200, hairStatus, hairSerial, testAccount, testOrder, null).running, "an order number alone does not prove running");
        hairStatus.put("data", JSONObject.NULL);
        check(QzxyApi.hairUsageResult(200, hairStatus, hairSerial, testAccount, testOrder, null) == QzxyApi.Usage.IDLE, "explicit empty status is idle");
        JSONObject delayed = new JSONObject().put("success", true).put("errorCode", 1)
                .put("errorMessage", "网络通讯慢,请稍后再试").put("data", JSONObject.NULL);
        QzxyApi.Usage awaiting = QzxyApi.hairUsageResult(200, delayed, hairSerial, testAccount, "", null);
        check(awaiting == QzxyApi.Usage.AWAITING_RESULT && awaiting != QzxyApi.Usage.IDLE, "pending result is distinct from idle");
        check(QzxyApi.canRequestHairStart(awaiting, false, ""), "allow a fresh confirmed start before a result exists");
        check(!QzxyApi.canRequestHairStart(awaiting, true, "") && !QzxyApi.canRequestHairStart(awaiting, false, testOrder),
                "a delayed result cannot enable a second paid start while the first is unresolved");
        check(!QzxyApi.canRequestHairStart(QzxyApi.Usage.OCCUPIED, false, ""), "known occupancy blocks start");
        try {
            QzxyApi.hairUsageResult(200, delayed.put("errorMessage", "缺少参数"), hairSerial, testAccount, "", null);
            throw new AssertionError("parameter rejection treated as delayed status");
        } catch (QzxyApi.Rejected expected) { check(expected.error == 1, "other business errors using code 1 still block start"); }
        try {
            QzxyApi.hairUsageResult(200, hairStatus.put("errorCode", 8), hairSerial, testAccount, testOrder, null);
            throw new AssertionError("expired login interpreted as stopped");
        } catch (QzxyApi.Rejected expected) { check(expected.expired, "new session-expiry code recognized"); }
        JSONObject settlement = new JSONObject().put("orderNo", testOrder).put("deviceSnCode", hairSerial).put("consumeMoney", 100)
                .put("orderAccountId", testAccount);
        check(QzxyApi.hairSettlementAmount(settlement, hairSerial, testAccount, testOrder).isEmpty(),
                "a provisional amount cannot clear an active order reminder");
        settlement.put("consumeTime", "2026-11-21 20:50:59");
        check(QzxyApi.hairSettlementAmount(settlement, hairSerial, testAccount, testOrder).equals("0.10"), "settlement uses milli-yuan");
        check(QzxyApi.hairSettlementAmount(settlement.put("consumeMoney", 0), hairSerial, testAccount, testOrder).equals("0.00"),
                "a finalized zero-charge order still ends recovery");
        try { QzxyApi.hairSettlementAmount(settlement, hairSerial, testAccount, "3"); throw new AssertionError("read the wrong settlement"); }
        catch (JSONException expected) { }
        try { QzxyApi.hairSettlementAmount(settlement, "FFFFFF000000", testAccount, testOrder); throw new AssertionError("read settlement for another device"); }
        catch (JSONException expected) { }
        try { QzxyApi.hairSettlementAmount(settlement, hairSerial, "3", testOrder); throw new AssertionError("read settlement for another account"); }
        catch (JSONException expected) { }
        try { new QzxyApi().startWasher(projectFour, hairWithModel, new QzxyApi.WasherMode("1", "示例", "1.00", "3"));
            throw new AssertionError("hair dryer can send washer start"); }
        catch (IllegalArgumentException expected) { }
        QzxyApi.Device dryer = new QzxyApi.Device("A0B1C2D3E4F5", identity.put("deviceName", "烘干机"), session);
        check(dryer.kind == QzxyApi.Kind.TUMBLE_DRYER && dryer.hasPreviewOnlyModes() && !dryer.supported,
                "standalone dryers can preview modes but do not use washer or water controls");
        try { new QzxyApi().startWasher(projectFour, dryer, new QzxyApi.WasherMode("1", "示例", "1.00", "3"));
            throw new AssertionError("standalone dryer can send washer start"); }
        catch (IllegalArgumentException expected) { }
        QzxyApi.Device washer = new QzxyApi.Device("A0B1C2D3E4F5", identity.put("bigTypeId", 6).put("deviceName", "洗衣机")
                .put("smallTypeId", 13).put("devTypeStatus", 7), session);
        check(washer.supported && washer.haier && !washer.isWater(), "use washer mode flow, not water controls");
        QzxyApi.Device washerDryer = new QzxyApi.Device("A0B1C2D3E4F5", identity.put("deviceName", "洗烘一体机"), session);
        check(washerDryer.supported && washerDryer.washDry && washerDryer.kind == QzxyApi.Kind.WASHER, "washer-dryer uses main modes");
        java.util.Map<String, QzxyApi.WasherMode> dryingModes = QzxyApi.washerModeList(new JSONArray()
                .put(new JSONObject().put("typeId", 41).put("typeName", "洗烘一体").put("modeMoneyYuan", "7.5"))
                .put(new JSONObject().put("typeId", 42).put("typeName", "单烘").put("modeMoneyYuan", "4"))
                .put(new JSONObject().put("typeId", 43).put("typeName", "标准洗").put("modeMoneyYuan", "3")), washerDryer);
        check(dryingModes.size() == 3 && dryingModes.get("41").includesDrying() && dryingModes.get("42").includesDrying()
                && !dryingModes.get("43").includesDrying(), "show provider-supplied laundry and drying options");
        try { new QzxyApi().start(session, washer); throw new AssertionError("washer can use water endpoint"); }
        catch (IllegalArgumentException expected) { }
        java.util.Map<String, QzxyApi.WasherMode> modes = QzxyApi.washerModeList(new JSONArray()
                .put(new JSONObject().put("modeId", 17).put("modeName", "标准洗").put("modeMoney", 3500).put("times", 1800))
                .put(new JSONObject().put("typeId", 17).put("typeName", "标准洗").put("modeMoneyYuan", "3.5").put("modeTimeMinute", "30"))
                .put(new JSONObject().put("typeId", 18).put("typeName", "快洗").put("modeMoneyYuan", "2").put("projectId", 8))
                .put(new JSONObject().put("typeId", 19).put("typeName", "投放").put("modeMoneyYuan", "1").put("positionId", 1))
                .put(new JSONObject().put("typeId", 21).put("typeName", "轻柔洗"))
                .put(new JSONObject().put("typeId", 22).put("typeName", "强力洗").put("modeMoneyYuan", "4"))
                .put(new JSONObject().put("typeId", 22).put("typeName", "强力洗").put("modeMoneyYuan", "5")), washer);
        check(modes.size() == 1 && modes.get("17").price.equals("3.50") && modes.get("17").minutes.equals("30"),
                "accept equivalent duplicate modes; reject add-ons, wrong projects, missing and conflicting prices");

        String serial = "A0B1C2D3E4F5";
        JSONObject washerIdle = new JSONObject("{\"success\":true,\"data\":{\"timeIds\":0}}");
        check(QzxyApi.washerUsageResult(200, washerIdle, serial, "") == QzxyApi.Usage.IDLE, "zero-order sentinel is idle");
        JSONObject washStatus = new JSONObject("{\"success\":true,\"data\":{\"timeIds\":\"cycle-1\",\"liquidOrderStatusDisplay\":\"漂洗\"}}");
        check(QzxyApi.washerUsageResult(200, washStatus, serial, "") == QzxyApi.Usage.OCCUPIED, "do not claim unowned washer orders");
        check(QzxyApi.washerUsageResult(200, washStatus, serial, "cycle-1").stage.equals("漂洗"), "status matches the order returned by start");
        washStatus.getJSONObject("data").put("isOwner", false);
        check(QzxyApi.washerUsageResult(200, washStatus, serial, "cycle-1") == QzxyApi.Usage.OCCUPIED, "explicit non-owner overrides order match");
        check(QzxyApi.washerUsageResult(200, new JSONObject("{\"success\":false,\"errorCode\":307}"), serial, "") == QzxyApi.Usage.OCCUPIED, "307 does not allow start");
        try { QzxyApi.washerUsageResult(200, new JSONObject("{\"success\":false,\"data\":null}"), serial, ""); throw new AssertionError("failed status treated as idle"); }
        catch (QzxyApi.Rejected expected) { }
        check(QzxyApi.usageResult(200, new JSONObject("{\"success\":true,\"data\":{\"orderNo\":null}}"), serial)
                == QzxyApi.Usage.IDLE, "explicit idle");
        check(QzxyApi.usageResult(200, new JSONObject("{\"success\":true,\"errorCode\":0,\"data\":null}"), serial)
                == QzxyApi.Usage.IDLE, "compatible null payload for a successful idle status");
        check(QzxyApi.usageResult(200, new JSONObject("{\"success\":true,\"data\":{}}"), serial)
                == QzxyApi.Usage.IDLE, "successful status may omit nullable order");
        check(QzxyApi.usageResult(200, new JSONObject("{\"success\":false,\"errorCode\":307,\"data\":null}"), serial)
                == QzxyApi.Usage.OCCUPIED, "empty occupied response is not idle");
        try { QzxyApi.usageResult(200, new JSONObject("{\"success\":false,\"data\":null}"), serial); throw new AssertionError("uncertain response treated as idle"); }
        catch (QzxyApi.Rejected expected) { }
        try { QzxyApi.usageResult(200, new JSONObject("{\"success\":true}"), serial); throw new AssertionError("malformed envelope treated as idle"); }
        catch (JSONException expected) { }
        String order = "13200000000000000001";
        JSONObject details = new JSONObject().put("orderNo", order).put("snCode", serial);
        JSONObject response = new JSONObject().put("success", true).put("data", details);
        check(QzxyApi.usageResult(200, response, serial).state.equals("occupied"), "missing owner is not own order");
        check(QzxyApi.usageResult(200, response, serial).order.isEmpty(), "cannot use another user's order identifier");
        details.put("isOwner", true);
        check(QzxyApi.usageResult(200, response, serial).order.equals(order), "preserve order identifier");
        check(QzxyApi.usageResult(200, response.put("errorCode", 307), serial).own(), "occupied response can contain user's own order");
        try { QzxyApi.usageResult(200, response, "FFB1C2D3E4F5"); throw new AssertionError("mismatched device status accepted"); }
        catch (JSONException expected) { }
        try { QzxyApi.payload(200, new JSONObject().put("success", true).put("errorCode", 307), false); throw new AssertionError("business error treated as success"); }
        catch (QzxyApi.Rejected e) { check(e.error == 307 && !e.expired, "preserve occupied status"); }
        try { QzxyApi.payload(200, new JSONObject().put("errorMessage", "请重新登录"), false); throw new AssertionError("expired session accepted"); }
        catch (QzxyApi.Rejected e) { check(e.expired, "detect expiry response"); }
        System.out.println("Qzxy QR, login protocol, bill parsing, device ownership and status checks passed");
    }
}
