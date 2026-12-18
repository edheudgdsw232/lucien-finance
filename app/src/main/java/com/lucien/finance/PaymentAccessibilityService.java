package com.lucien.finance;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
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
 * Opt-in accessibility reader. Reads text exposed in the foreground UI only.
 * It does not capture screenshots, keystrokes, passwords, or hidden app data.
 */
public class PaymentAccessibilityService extends AccessibilityService {
    private static final String PREFS="lucien_expense_monitor", QUEUE="pending_expenses";
    private static final Pattern AMOUNT=Pattern.compile("[¥￥]\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)");
    private static final Pattern AMOUNT_PLAIN=Pattern.compile("(^|\\s)([0-9]+\\.[0-9]{2})(?=\\s|$)");
    private long lastAt=0;
    private String lastHash="";

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if(event==null) return;
        CharSequence pkgCs=event.getPackageName();
        String pkg=pkgCs==null?"":pkgCs.toString();
        if(!"com.tencent.mm".equals(pkg) && !"com.eg.android.AlipayGphone".equals(pkg)) return;
        if(event.getEventType()!=AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
           event.getEventType()!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
           event.getEventType()!=AccessibilityEvent.TYPE_VIEW_SCROLLED) return;
        AccessibilityNodeInfo root=getRootInActiveWindow();
        if(root==null) return;
        StringBuilder sb=new StringBuilder();
        collect(root,sb,0);
        String body=sb.toString().replaceAll("\\s+"," ").trim();
        if(body.length()<3) return;
        // WeChat Pay chat cards commonly say "已支付" rather than "支付成功".
        // Do not reject the whole conversation just because an older message mentions a refund.
        boolean paid = body.contains("已支付") || body.contains("支付成功") || body.contains("付款成功") || ("com.tencent.mm".equals(pkg) && body.contains("使用") && body.contains("支付"));
        if(!paid || body.contains("已全额退款") && !body.contains("已支付")) return;
        // Conversation screens may contain several old cards; prefer the last visible
        // currency amount, which is normally the newest card in the accessibility tree.
        Matcher m=AMOUNT.matcher(body);
        double amount=-1;
        while(m.find()) { try { amount=Double.parseDouble(m.group(1).replace(",","")); } catch(Exception ignored){} }
        if(amount<=0) {
            Matcher p=AMOUNT_PLAIN.matcher(body);
            while(p.find()) { try { double v=Double.parseDouble(p.group(2)); if(v>0 && v<10000000){amount=v;} } catch(Exception ignored){} }
        }
        if(amount<=0 || amount>=10000000) return;
        String merchant=merchant(body);
        String fingerprint=pkg+"|"+String.format(Locale.US,"%.2f",amount)+"|"+merchant+"|"+body;
        String hash=sha(fingerprint);
        long now=System.currentTimeMillis();
        if(hash.equals(lastHash) && now-lastAt<12000) return;
        lastHash=hash; lastAt=now;
        try {
            JSONObject item=new JSONObject();
            item.put("id",now); item.put("sourceId","a11y-"+hash);
            item.put("type","expense"); item.put("amount",amount);
            item.put("currency","CNY"); item.put("fxToCny",1);
            item.put("date",new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(new Date(now)));
            item.put("category",category(merchant+" "+body));
            item.put("account","com.tencent.mm".equals(pkg)?"微信支付":"支付宝");
            item.put("note",merchant.isEmpty()?"前台支付页面识别":merchant);
            item.put("source","无障碍界面识别"); enqueue(item);
        } catch(Exception ignored){}
    }
    private void collect(AccessibilityNodeInfo n,StringBuilder out,int depth) {
        if(n==null || depth>35 || out.length()>12000) return;
        CharSequence t=n.getText(), d=n.getContentDescription();
        if(t!=null && t.length()>0) out.append(t).append(' ');
        if(d!=null && d.length()>0) out.append(d).append(' ');
        for(int i=0;i<n.getChildCount();i++) collect(n.getChild(i),out,depth+1);
    }
    private void enqueue(JSONObject item) {
        synchronized(ExpenseNotificationListener.class) {
            SharedPreferences p=getSharedPreferences(PREFS,MODE_PRIVATE);
            JSONArray old;
            try{old=new JSONArray(p.getString(QUEUE,"[]"));}catch(Exception e){old=new JSONArray();}
            String id=item.optString("sourceId");
            for(int i=0;i<old.length();i++){JSONObject x=old.optJSONObject(i);if(x!=null&&id.equals(x.optString("sourceId")))return;}
            old.put(item); JSONArray keep=new JSONArray();
            for(int i=Math.max(0,old.length()-100);i<old.length();i++)keep.put(old.opt(i));
            p.edit().putString(QUEUE,keep.toString()).apply();
        }
    }
    private String merchant(String s) {
        String[] stop={"当前状态","支付时间","商品","商户全称","商户名称","收单机构","支付方式","交易单号","订单编号","账单详情","微信支付","支付宝"};
        for(String key:stop){int i=s.indexOf(key); if(i>0){String v=s.substring(0,i).trim(); if(v.length()>1&&v.length()<50)return v;}}
        return "";
    }
    private String category(String s){
        if(has(s,"餐","饭","食堂","奶茶","咖啡","外卖","美团","饿了么"))return "餐饮";
        if(has(s,"地铁","公交","打车","滴滴","高德","铁路","火车","机票","加油"))return "交通";
        if(has(s,"超市","便利店","淘宝","天猫","京东","拼多多","购物"))return "购物";
        return "其他";
    }
    private boolean has(String s,String...a){for(String x:a)if(s.contains(x))return true;return false;}
    private String sha(String s){try{byte[] b=MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8"));StringBuilder x=new StringBuilder();for(byte v:b)x.append(String.format(Locale.US,"%02x",v));return x.toString();}catch(Exception e){return ""+s.hashCode();}}
    @Override public void onInterrupt(){}
}
