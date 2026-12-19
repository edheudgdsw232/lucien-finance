package com.lucien.finance;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.view.Display;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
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
    private long lastScreenshotAt=0;
    private boolean screenshotInFlight=false;
    private final android.os.Handler retryHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable retryCapture=()->captureAndRecognize("com.tencent.mm");

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if(event==null) return;
        CharSequence pkgCs=event.getPackageName();
        String pkg=pkgCs==null?"":pkgCs.toString();
        if(!"com.tencent.mm".equals(pkg) && !"com.eg.android.AlipayGphone".equals(pkg)) return;
        if(event.getEventType()!=AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
           event.getEventType()!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
           event.getEventType()!=AccessibilityEvent.TYPE_VIEW_SCROLLED) return;
        if("com.tencent.mm".equals(pkg) && event.getEventType()==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            retryHandler.removeCallbacks(retryCapture);
            retryHandler.postDelayed(retryCapture,650);
            retryHandler.postDelayed(retryCapture,1500);
            retryHandler.postDelayed(retryCapture,2600);
        }
        AccessibilityNodeInfo root=getRootInActiveWindow();
        if(root==null) {
            debug("已收到微信事件，但当前窗口 root=null；尝试直接对当前屏幕进行本地OCR；eventType="+event.getEventType());
            if("com.tencent.mm".equals(pkg)) captureAndRecognize(pkg);
            return;
        }
        StringBuilder sb=new StringBuilder();
        collect(root,sb,0);
        String body=sb.toString().replaceAll("\\s+"," ").trim();
        if(body.length()<3) {
            debug("事件已收到，但页面没有可读文字；微信前台启动本地OCR探测");
            if("com.tencent.mm".equals(pkg)) captureAndRecognize(pkg);
            return;
        }
        String candidate=findPaymentCard(root,0);
        // WeChat's post-payment success screen is a standalone confirmation page.
        // Its accessibility tree may split merchant, status and amount into siblings,
        // so use the full foreground window only for this highly specific screen.
        if(candidate.isEmpty() && "com.tencent.mm".equals(pkg) &&
                body.contains("支付成功") && AMOUNT.matcher(body).find() &&
                !hasRefundCue(body)) {
            candidate=body;
            debug("检测到微信独立支付成功页面，启用整页识别；长度="+body.length());
        }
        if(candidate.isEmpty()) {
            boolean cue=hasPaymentCue(body);
            boolean currencyAmount=AMOUNT.matcher(body).find();
            boolean plainAmount=AMOUNT_PLAIN.matcher(body).find();
            boolean refund=hasRefundCue(body);
            if("com.tencent.mm".equals(pkg) && !refund) {
                debug("微信前台未匹配到付款卡片，独立启动本地屏幕OCR；长度="+body.length()+
                        "；付款标记="+cue+"；币种金额="+currencyAmount+
                        "；纯数字金额="+plainAmount+"；事件="+event.getEventType());
                captureAndRecognize(pkg);
            } else {
                debug("页面文字已读取但未匹配卡片；长度="+body.length()+
                        "；付款标记="+cue+"；带币种金额="+currencyAmount+
                        "；纯数字金额="+plainAmount+"；退款标记="+refund+
                        "；事件="+event.getEventType());
            }
            return;
        }
        Matcher m=AMOUNT.matcher(candidate);
        double amount=-1;
        while(m.find()) { try { amount=Double.parseDouble(m.group(1).replace(",","")); } catch(Exception ignored){} }
        // Some WeChat accessibility nodes expose "5.00" but omit the ¥ symbol.
        if(amount<=0) {
            Matcher plain=AMOUNT_PLAIN.matcher(candidate);
            while(plain.find()) { try { amount=Double.parseDouble(plain.group(2).replace(",","")); } catch(Exception ignored){} }
        }
        if(amount<=0 || amount>=10000000) { debug("找到付款卡片，但金额无法解析"); return; }
        String merchant=merchant(candidate);
        recordPayment(pkg,candidate,body,amount,merchant,"无障碍界面识别");
    }
    private void captureAndRecognize(final String pkg) {
        if(Build.VERSION.SDK_INT<30) {
            debug("当前Android版本不支持无障碍截图OCR（需要Android 11及以上）");
            return;
        }
        AccessibilityNodeInfo active=getRootInActiveWindow();
        if(active==null || !pkg.contentEquals(active.getPackageName()==null?"":active.getPackageName())) return;
        long now=System.currentTimeMillis();
        if(screenshotInFlight || now-lastScreenshotAt<400) return;
        screenshotInFlight=true;
        lastScreenshotAt=now;
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY,getMainExecutor(),new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult result) {
                    Bitmap bitmap=null;
                    try {
                        HardwareBuffer buffer=result.getHardwareBuffer();
                        bitmap=Bitmap.wrapHardwareBuffer(buffer,result.getColorSpace());
                        buffer.close();
                    } catch(Exception e) {
                        screenshotInFlight=false;
                        debug("屏幕截图转换失败："+e.getClass().getSimpleName());
                        return;
                    }
                    if(bitmap==null) {
                        screenshotInFlight=false;
                        debug("屏幕截图为空，无法进行OCR");
                        return;
                    }
                    final Bitmap imageBitmap=bitmap;
                    final TextRecognizer recognizer=TextRecognition.getClient(
                            new ChineseTextRecognizerOptions.Builder().build());
                    recognizer.process(InputImage.fromBitmap(imageBitmap,0))
                        .addOnSuccessListener(resultText -> {
                            String text=resultText.getText()==null?"":resultText.getText();
                            String normalized=normalizeOcrText(text);
                            boolean explicitFailure=containsAny(normalized,
                                    "支付失败","付款失败","交易失败","支付取消","付款取消","已退款","退款成功","退款金额");
                            boolean refund=hasRefundCue(normalized);
                            double amount=parseOcrAmount(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC));
                            // The WeChat success screen also contains the distinctive
                            // "Return to merchant" action. Some OEM/font combinations
                            // cause ML Kit to miss the final 成功 characters.
                            boolean explicitSuccess=containsAny(normalized,
                                    "支付成功","付款成功","交易成功","付款完成","支付完成");
                            boolean success=!explicitFailure && explicitSuccess && normalized.contains("返回商家");
                            if(success && !refund && amount>0 && amount<10000000) {
                                String shop=merchant(text);
                                recordPayment(pkg,text,text,amount,shop,"本地屏幕OCR");
                            } else {
                                debug("OCR完成但未满足记账条件；成功标记="+success+
                                        "；支付词="+normalized.contains("支付")+
                                        "；成功词="+normalized.contains("成功")+
                                        "；失败词="+explicitFailure+
                                        "；金额="+(amount>0)+"；解析金额="+(amount>0?String.format(Locale.US,"%.2f",amount):"无")+
                                        "；退款标记="+refund+"；京东标记="+normalized.contains("京东")+
                                        "；返回商家标记="+normalized.contains("返回商家")+
                                        "；文字长度="+text.length());
                            }
                        })
                        .addOnFailureListener(e -> debug("本地OCR识别失败："+e.getClass().getSimpleName()))
                        .addOnCompleteListener(task -> {
                            imageBitmap.recycle();
                            recognizer.close();
                            screenshotInFlight=false;
                        });
                }
                @Override public void onFailure(int errorCode) {
                    screenshotInFlight=false;
                    debug("Android拒绝屏幕截图；错误码="+errorCode);
                }
            });
        } catch(Exception e) {
            screenshotInFlight=false;
            debug("启动屏幕OCR失败："+e.getClass().getSimpleName());
        }
    }

    private double parseOcrAmount(String normalized) {
        if(normalized==null || normalized.isEmpty()) return -1;
        Matcher currency=Pattern.compile("[¥￥]\\s*([0-9][0-9,]*\\s*\\.\\s*[0-9]{2})(?![0-9])").matcher(normalized);
        double amount=-1;
        while(currency.find()) {
            try { amount=Double.parseDouble(currency.group(1).replace(",","").replaceAll("\\s+","")); }
            catch(Exception ignored) {}
        }
        if(amount>0) return amount;
        // Accept a decimal even when OCR attaches it directly to Chinese text.
        Matcher decimal=Pattern.compile("(?<![0-9])([0-9]{1,6}\\.[0-9]{2})(?![0-9])").matcher(normalized);
        while(decimal.find()) {
            try { amount=Double.parseDouble(decimal.group(1)); }
            catch(Exception ignored) {}
        }
        return amount;
    }

    private String normalizeOcrText(String value) {
        if(value==null) return "";
        // ML Kit may split Chinese status words across lines or insert spaces/punctuation.
        return value.replaceAll("\\s+","")
                .replaceAll("[，。,.!?！？:：;；、·•\\-—_]+","");
    }

    private boolean containsAny(String value,String... terms) {
        if(value==null) return false;
        for(String term:terms) if(value.contains(term)) return true;
        return false;
    }

    private void recordPayment(String pkg,String candidate,String body,double amount,
                               String merchant,String source) {
        if(amount<=0 || amount>=10000000) return;
        String fingerprint=pkg+"|"+String.format(Locale.US,"%.2f",amount)+"|"+
                merchant+"|"+(System.currentTimeMillis()/30000);
        String hash=sha(fingerprint);
        long now=System.currentTimeMillis();
        if(hash.equals(lastHash) && now-lastAt<30000) return;
        lastHash=hash; lastAt=now;
        try {
            JSONObject item=new JSONObject();
            item.put("id",now); item.put("sourceId","payment-"+hash);
            item.put("type","expense"); item.put("amount",amount);
            item.put("currency","CNY"); item.put("fxToCny",1);
            item.put("date",new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(new Date(now)));
            item.put("category",category(merchant+" "+body));
            item.put("account","com.tencent.mm".equals(pkg)?"微信支付":"支付宝");
            item.put("note",merchant.isEmpty()?"前台支付页面识别":merchant);
            item.put("source",source); enqueue(item);
            debug(source+"识别成功："+String.format(Locale.US,"¥%.2f",amount)+
                    (merchant.isEmpty()?"":"；商户="+merchant));
        } catch(Exception e) { debug("写入本地记账队列失败："+e.getClass().getSimpleName()); }
    }

    private String findPaymentCard(AccessibilityNodeInfo n,int depth) {
        if(n==null || depth>24) return "";
        // Search smaller child subtrees first. Never let an unrelated refund elsewhere
        // on the chat screen veto a valid payment card.
        for(int i=0;i<n.getChildCount();i++) {
            String found=findPaymentCard(n.getChild(i),depth+1);
            if(!found.isEmpty()) return found;
        }
        StringBuilder own=new StringBuilder();
        collect(n,own,0);
        String text=own.toString().replaceAll("\\s+"," ").trim();
        if(text.isEmpty() || text.length()>=1800) return "";
        boolean cue=hasPaymentCue(text);
        // Accept currency-prefixed and plain decimal amounts: WeChat may expose
        // the amount text without its visual ¥ symbol through Accessibility.
        boolean money=AMOUNT.matcher(text).find() || AMOUNT_PLAIN.matcher(text).find();
        // Refund exclusion is scoped to this candidate card, not the whole window.
        boolean refund=hasRefundCue(text);
        return cue && money && !refund ? text : "";
    }
    private boolean hasPaymentCue(String text) {
        return text.contains("已支付") || text.contains("支付成功") ||
                text.contains("付款成功") || (text.contains("使用") && text.contains("支付"));
    }
    private boolean hasRefundCue(String text) {
        return text.contains("退款金额") || text.contains("已退款") ||
                text.contains("退款成功") || text.contains("已全额退款") ||
                text.contains("退款到") || text.contains("退款方式");
    }
    private void debug(String value) { try { getSharedPreferences(PREFS,MODE_PRIVATE).edit().putString("payment_recognition_debug",new SimpleDateFormat("HH:mm:ss",Locale.US).format(new Date())+" "+value).apply(); } catch(Exception ignored){} }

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
        // On WeChat's success screen, merchant appears after "支付成功"
        // and before the currency amount (e.g. "支付成功 京东 ¥7.35").
        int success=s.indexOf("支付成功");
        if(success>=0) {
            String tail=s.substring(success+"支付成功".length()).trim();
            Matcher amount=AMOUNT.matcher(tail);
            if(amount.find()) {
                String value=tail.substring(0,amount.start()).trim();
                if(value.length()>0 && value.length()<50) return value;
            }
        }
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
