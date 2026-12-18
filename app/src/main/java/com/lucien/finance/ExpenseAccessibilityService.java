package com.lucien.finance;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.content.SharedPreferences;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Experimental, on-screen payment receipt reader.
 * It only inspects the active UI of WeChat/Alipay, extracts minimal receipt fields,
 * and never stores raw screen text, chat messages, screenshots, or contact details.
 */
public class ExpenseAccessibilityService extends AccessibilityService {
    private static final String PREFS = "lucien_expense_monitor";
    private static final String QUEUE = "pending_expenses";
    private static final String WECHAT = "com.tencent.mm";
    private static final String ALIPAY = "com.eg.android.AlipayGphone";
    private static final long MIN_INTERVAL_MS = 900L;
    private long lastScanAt = 0L;
    private String lastFingerprint = "";

    private static final Pattern AMOUNT = Pattern.compile("(?:[¥￥]\\s*)-?([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*(?:元)?");
    private static final Pattern MERCHANT_LABEL = Pattern.compile("(?:商户名称|商户全称)\\s*[:：]?\\s*([^\\n]{2,48})");
    private static final Pattern TRANSACTION_ID = Pattern.compile("(?:交易单号|商户单号)\\s*[:：]?\\s*([0-9A-Za-z-]{8,48})");

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence packageName = event.getPackageName();
        if (packageName == null) return;
        String pkg = packageName.toString();
        if (!WECHAT.equals(pkg) && !ALIPAY.equals(pkg)) return;

        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                && type != AccessibilityEvent.TYPE_VIEW_SCROLLED) return;

        long now = SystemClock.elapsedRealtime();
        if (now - lastScanAt < MIN_INTERVAL_MS) return;
        lastScanAt = now;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        StringBuilder out = new StringBuilder(1024);
        collectVisibleText(root, out, 0);
        String body = out.toString().trim();
        if (body.isEmpty()) return;

        // Require an explicit payment-success state; ignore transfers, incoming receipts and refunds.
        if (containsAny(body, "退款", "已退款", "退款成功", "已退回", "收款", "已被接收", "转账", "红包", "提现")) return;
        if (!containsAny(body, "支付成功", "付款成功", "消费成功", "扣款成功", "已支付")) return;

        Matcher amountMatcher = AMOUNT.matcher(body);
        double amount = -1;
        while (amountMatcher.find()) {
            try {
                double candidate = Double.parseDouble(amountMatcher.group(1).replace(",", ""));
                if (candidate > 0 && candidate < 10000000) {
                    amount = candidate;
                    break;
                }
            } catch (Exception ignored) { }
        }
        if (amount <= 0) return;

        String merchant = extractMerchant(body);
        String transactionId = extractTransactionId(body);
        String date = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        String fingerprint = pkg + "|" + (transactionId.isEmpty()
                ? String.format(Locale.US, "%.2f|%s|%s", amount, merchant, date)
                : transactionId);
        if (fingerprint.equals(lastFingerprint)) return;
        lastFingerprint = fingerprint;

        String account = WECHAT.equals(pkg) ? "微信支付" : "支付宝";
        String category = classify(merchant);
        try {
            JSONObject item = new JSONObject();
            item.put("id", System.currentTimeMillis());
            item.put("sourceId", digest(fingerprint));
            item.put("type", "expense");
            item.put("amount", amount);
            item.put("currency", "CNY");
            item.put("fxToCny", 1);
            item.put("date", date);
            item.put("category", category);
            item.put("account", account);
            item.put("note", merchant.isEmpty() ? "支付页面自动识别（待核对）" : merchant);
            item.put("source", "accessibility_receipt");
            enqueue(item);
        } catch (Exception ignored) { }
    }

    private void collectVisibleText(AccessibilityNodeInfo node, StringBuilder out, int depth) {
        if (node == null || depth > 24 || out.length() > 12000) return;
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        append(out, text);
        append(out, description);
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) collectVisibleText(child, out, depth + 1);
        }
    }

    private static void append(StringBuilder out, CharSequence value) {
        if (value == null) return;
        String s = value.toString().trim();
        if (!s.isEmpty()) out.append(s).append('\n');
    }

    private static String extractMerchant(String body) {
        Matcher m = MERCHANT_LABEL.matcher(body);
        if (m.find()) return clean(m.group(1));
        Matcher a = Pattern.compile("(?:你在|您在)([^\\n]{2,32}?)(?:消费|付款|支付)").matcher(body);
        if (a.find()) return clean(a.group(1));
        return "";
    }

    private static String extractTransactionId(String body) {
        Matcher m = TRANSACTION_ID.matcher(body);
        return m.find() ? clean(m.group(1)) : "";
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("[，。,:：;；].*$", "").trim();
    }

    private static String classify(String merchant) {
        if (containsAny(merchant, "餐", "饭", "食堂", "奶茶", "咖啡", "面包", "外卖", "美团", "饿了么", "肯德基", "麦当劳", "星巴克", "瑞幸")) return "餐饮";
        if (containsAny(merchant, "地铁", "公交", "打车", "滴滴", "高德", "铁路", "火车", "机票", "加油", "停车")) return "交通";
        if (containsAny(merchant, "酒店", "宾馆", "民宿", "住宿")) return "住宿";
        if (containsAny(merchant, "超市", "便利店", "淘宝", "天猫", "京东", "拼多多", "购物")) return "购物";
        if (containsAny(merchant, "课程", "学校", "书店", "图书", "考试", "教育")) return "学习";
        return "其他";
    }

    private static boolean containsAny(String s, String... words) {
        for (String word : words) if (s.contains(word)) return true;
        return false;
    }

    private void enqueue(JSONObject item) {
        synchronized (ExpenseAccessibilityService.class) {
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            JSONArray old;
            try { old = new JSONArray(prefs.getString(QUEUE, "[]")); }
            catch (Exception e) { old = new JSONArray(); }
            String sourceId = item.optString("sourceId");
            for (int i = 0; i < old.length(); i++) {
                JSONObject existing = old.optJSONObject(i);
                if (existing != null && sourceId.equals(existing.optString("sourceId"))) return;
            }
            old.put(item);
            JSONArray trimmed = new JSONArray();
            int start = Math.max(0, old.length() - 100);
            for (int i = start; i < old.length(); i++) trimmed.put(old.opt(i));
            prefs.edit().putString(QUEUE, trimmed.toString()).apply();
        }
    }

    private static String digest(String input) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : bytes) out.append(String.format(Locale.US, "%02x", b));
            return out.toString();
        } catch (Exception e) { return Integer.toHexString(input.hashCode()); }
    }

    @Override public void onInterrupt() { }
}