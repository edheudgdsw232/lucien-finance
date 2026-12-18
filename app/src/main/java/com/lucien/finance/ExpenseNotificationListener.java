package com.lucien.finance;

import android.app.Notification;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.os.Bundle;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads only visible payment notifications from WeChat Pay and Alipay.
 * It stores minimal transaction fields locally; notification text is never persisted.
 */
public class ExpenseNotificationListener extends NotificationListenerService {
    private static final String PREFS = "lucien_expense_monitor";
    private static final String QUEUE = "pending_expenses";
    private static final String WECHAT = "com.tencent.mm";
    private static final String ALIPAY = "com.eg.android.AlipayGphone";
    private static final Pattern AMOUNT = Pattern.compile("(?:[¥￥]\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)|([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*元)");
    private static final Pattern MERCHANT_1 = Pattern.compile("(?:你在|您在)(.{2,32}?)(?:消费|付款|支付)");
    private static final Pattern MERCHANT_2 = Pattern.compile("(?:付款给|支付给|向)(.{2,32}?)(?:付款|支付|成功|消费|\\s|，|。|$)");

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.isOngoing()) return;
        String pkg = sbn.getPackageName();
        if (!WECHAT.equals(pkg) && !ALIPAY.equals(pkg)) return;
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) return;
        Bundle e = n.extras;
        String title = value(e.getCharSequence(Notification.EXTRA_TITLE));
        String text = value(e.getCharSequence(Notification.EXTRA_TEXT));
        String big = value(e.getCharSequence(Notification.EXTRA_BIG_TEXT));
        String sub = value(e.getCharSequence(Notification.EXTRA_SUB_TEXT));
        String body = (title + " " + text + " " + big + " " + sub).trim();
        if (body.isEmpty()) return;

        // Ignore incoming transfers, refunds, red packets, and generic account alerts.
        if (containsAny(body, "退款", "已退回", "退还", "收款", "到账", "转账", "红包", "提现", "银行卡余额", "余额变动")) return;
        if (!containsAny(body, "支付成功", "付款成功", "扣款成功", "消费成功", "已支付", "付款凭证", "支付凭证")) return;

        Matcher m = AMOUNT.matcher(body);
        double amount = -1;
        while (m.find()) {
            try {
                String rawAmount = m.group(1) != null ? m.group(1) : m.group(2);\n                double candidate = Double.parseDouble(rawAmount.replace(",", ""));
                if (candidate > 0 && candidate < 10000000) { amount = candidate; break; }
            } catch (Exception ignored) { }
        }
        if (amount <= 0) return;

        String merchant = extractMerchant(body);
        String category = classify(merchant + " " + body);
        String account = WECHAT.equals(pkg) ? "微信支付" : "支付宝";
        String date = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(sbn.getPostTime()));
        String sourceId = digest(pkg + "|" + sbn.getPostTime() + "|" + title + "|" + text + "|" + big);
        try {
            JSONObject item = new JSONObject();
            item.put("id", System.currentTimeMillis());
            item.put("sourceId", sourceId);
            item.put("type", "expense");
            item.put("amount", amount);
            item.put("currency", "CNY");
            item.put("fxToCny", 1);
            item.put("date", date);
            item.put("category", category);
            item.put("account", account);
            item.put("note", merchant.isEmpty() ? "付款通知自动识别" : merchant);
            item.put("source", account);
            enqueue(item);
        } catch (Exception ignored) { }
    }

    private void enqueue(JSONObject item) {
        synchronized (ExpenseNotificationListener.class) {
            SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
            JSONArray old;
            try { old = new JSONArray(p.getString(QUEUE, "[]")); } catch (Exception e) { old = new JSONArray(); }
            String id = item.optString("sourceId");
            for (int i = 0; i < old.length(); i++) {
                JSONObject x = old.optJSONObject(i);
                if (x != null && id.equals(x.optString("sourceId"))) return;
            }
            old.put(item);
            JSONArray trimmed = new JSONArray();
            int start = Math.max(0, old.length() - 100);
            for (int i = start; i < old.length(); i++) trimmed.put(old.opt(i));
            p.edit().putString(QUEUE, trimmed.toString()).apply();
        }
    }

    private static String extractMerchant(String body) {
        Matcher a = MERCHANT_1.matcher(body);
        if (a.find()) return cleanMerchant(a.group(1));
        Matcher b = MERCHANT_2.matcher(body);
        if (b.find()) return cleanMerchant(b.group(1));
        return "";
    }

    private static String cleanMerchant(String s) {
        return s == null ? "" : s.replaceAll("[，。,:：;；].*$", "").trim();
    }

    private static String classify(String s) {
        if (containsAny(s, "餐", "饭", "食堂", "奶茶", "咖啡", "面包", "外卖", "美团", "饿了么", "肯德基", "麦当劳", "星巴克", "瑞幸")) return "餐饮";
        if (containsAny(s, "地铁", "公交", "打车", "滴滴", "高德", "铁路", "火车", "机票", "加油", "停车")) return "交通";
        if (containsAny(s, "酒店", "宾馆", "民宿", "住宿")) return "住宿";
        if (containsAny(s, "超市", "便利店", "淘宝", "天猫", "京东", "拼多多", "购物")) return "购物";
        if (containsAny(s, "课程", "学校", "书店", "图书", "考试", "教育")) return "学习";
        return "其他";
    }

    private static boolean containsAny(String s, String... words) {
        for (String w : words) if (s.contains(w)) return true;
        return false;
    }
    private static String value(CharSequence s) { return s == null ? "" : s.toString(); }
    private static String digest(String input) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(input.getBytes("UTF-8"));
            StringBuilder out = new StringBuilder();
            for (byte b : bytes) out.append(String.format(Locale.US, "%02x", b));
            return out.toString();
        } catch (Exception e) { return input.hashCode() + ""; }
    }
}
