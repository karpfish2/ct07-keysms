package io.github.keysms;

import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Telephony;
import android.telephony.SmsManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Отправка SMS. Приложение по умолчанию само ведёт провайдер: пишет в outbox, по статусу переводит
 * в sent/failed (система за него этого не делает). Не по умолчанию — только отправляет, запись делает система.
 */
final class Sender {
    static final String ACTION_SENT = "io.github.keysms.SENT", ACTION_DELIVERED = "io.github.keysms.DELIVERED";
    static final String EXTRA_LAST = "last", EXTRA_ADDR = "addr";
    static final int STATUS_NONE = -1, STATUS_COMPLETE = 0, STATUS_PENDING = 32, STATUS_FAILED = 64;
    private static final AtomicInteger REQ = new AtomicInteger((int) (System.currentTimeMillis() & 0xFFFFF) << 4);

    private Sender() {}

    static boolean isDefault(Context c) {
        try {
            if (c.getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(c))) return true;
        } catch (Exception ignored) {
        }
        // Android 10+ (эмулятор): основное SMS — роль, а getDefaultSmsPackage старому targetSdk отдаёт null
        return android.os.Build.VERSION.SDK_INT >= 29 && Roles.smsHeld(c);
    }

    /** Отдельный класс: RoleManager нет на API 23, и CT07 его никогда не загрузит. */
    private static final class Roles {
        static boolean smsHeld(Context c) {
            try {
                android.app.role.RoleManager rm = c.getSystemService(android.app.role.RoleManager.class);
                return rm != null && rm.isRoleHeld(android.app.role.RoleManager.ROLE_SMS);
            } catch (Throwable e) {
                return false;
            }
        }
    }

    /** Активные SIM по порядку слотов (нужен READ_PHONE_STATE). */
    static List<SubscriptionInfo> subs(Context c) {
        List<SubscriptionInfo> l = null;
        try {
            l = SubscriptionManager.from(c).getActiveSubscriptionInfoList();
        } catch (Exception ignored) {
        }
        if (l == null) return new ArrayList<>();
        l = new ArrayList<>(l);
        Collections.sort(l, new Comparator<SubscriptionInfo>() {
            @Override
            public int compare(SubscriptionInfo a, SubscriptionInfo b) {
                return Integer.compare(a.getSimSlotIndex(), b.getSimSlotIndex());
            }
        });
        return l;
    }

    static String simName(List<SubscriptionInfo> subs, int subId) {
        for (SubscriptionInfo s : subs) {
            if (s.getSubscriptionId() == subId) {
                CharSequence n = s.getDisplayName();
                return "SIM" + (s.getSimSlotIndex() + 1) + (n != null && n.length() > 0 ? " · " + n : "");
            }
        }
        return null;
    }

    /**
     * Отправить текст получателям. threadId — беседа или -1 (тогда найдётся/создастся).
     * Возвращает thread_id беседы (или -1, если приложение не по умолчанию).
     */
    static long send(Context c, List<String> addrs, String body, int subId, boolean report, long threadId) {
        boolean def = isDefault(c);
        long tid = threadId;
        if (def && tid <= 0) {
            try {
                tid = addrs.size() == 1 ? Telephony.Threads.getOrCreateThreadId(c, addrs.get(0))
                        : Telephony.Threads.getOrCreateThreadId(c, new HashSet<>(addrs));
            } catch (Exception e) {
                tid = -1;
            }
        }
        ContentResolver cr = c.getContentResolver();
        for (String a : addrs) {
            Uri uri = null;
            if (def) {
                ContentValues v = new ContentValues();
                v.put("address", a);
                v.put("body", body);
                v.put("date", System.currentTimeMillis());
                v.put("read", 1);
                v.put("seen", 1);
                v.put("status", report ? STATUS_PENDING : STATUS_NONE);
                if (tid > 0) v.put("thread_id", tid);
                if (subId >= 0) v.put("sub_id", subId);
                try {
                    uri = cr.insert(Telephony.Sms.Outbox.CONTENT_URI, v);
                } catch (Exception e) {
                    v.remove("sub_id");
                    try {
                        uri = cr.insert(Telephony.Sms.Outbox.CONTENT_URI, v);
                    } catch (Exception ignored) {
                    }
                }
            }
            dispatch(c, uri, a, body, subId, report);
        }
        return tid;
    }

    /** Повторить неотправленное: то же сообщение снова в outbox и в радио. */
    static void resend(Context c, Store.Msg m, int subId, boolean report) {
        Uri uri = ContentUris.withAppendedId(Store.SMS, m.id);
        ContentValues v = new ContentValues();
        v.put("type", Telephony.Sms.MESSAGE_TYPE_OUTBOX);
        v.put("date", System.currentTimeMillis());
        v.put("error_code", 0);
        v.put("status", report ? STATUS_PENDING : STATUS_NONE);
        try {
            c.getContentResolver().update(uri, v, null, null);
        } catch (Exception ignored) {
        }
        dispatch(c, uri, m.address, m.body, subId, report);
    }

    private static void dispatch(Context c, Uri uri, String addr, String body, int subId, boolean report) {
        try {
            SmsManager sm = subId >= 0 ? SmsManager.getSmsManagerForSubscriptionId(subId) : SmsManager.getDefault();
            ArrayList<String> parts = sm.divideMessage(body);
            int n = parts.size();
            ArrayList<PendingIntent> sent = new ArrayList<>(n);
            ArrayList<PendingIntent> deliv = report ? new ArrayList<PendingIntent>(n) : null;
            for (int k = 0; k < n; k++) {
                boolean last = k == n - 1;
                Intent i = new Intent(ACTION_SENT, uri, c, StatusReceiver.class)
                        .putExtra(EXTRA_LAST, last).putExtra(EXTRA_ADDR, addr);
                sent.add(PendingIntent.getBroadcast(c, REQ.incrementAndGet(), i, PendingIntent.FLAG_UPDATE_CURRENT));
                if (deliv != null) {
                    if (!last) deliv.add(null);
                    else {
                        Intent d = new Intent(ACTION_DELIVERED, uri, c, StatusReceiver.class).putExtra(EXTRA_ADDR, addr);
                        deliv.add(PendingIntent.getBroadcast(c, REQ.incrementAndGet(), d, PendingIntent.FLAG_UPDATE_CURRENT));
                    }
                }
            }
            if (n == 1) sm.sendTextMessage(addr, null, parts.get(0), sent.get(0), deliv == null ? null : deliv.get(0));
            else sm.sendMultipartTextMessage(addr, null, parts, sent, deliv);
        } catch (Exception e) {
            markFailed(c, uri, -1);
            Notifier.failed(c, addr);
        }
    }

    static void markSent(Context c, Uri uri) {
        if (uri == null) return;
        ContentValues v = new ContentValues();
        v.put("type", Telephony.Sms.MESSAGE_TYPE_SENT);
        try {
            // только из outbox: если другая часть уже не ушла, сообщение остаётся «не отправлено»
            c.getContentResolver().update(uri, v, "type=" + Telephony.Sms.MESSAGE_TYPE_OUTBOX, null);
        } catch (Exception ignored) {
        }
    }

    static void markFailed(Context c, Uri uri, int err) {
        if (uri == null) return;
        ContentValues v = new ContentValues();
        v.put("type", Telephony.Sms.MESSAGE_TYPE_FAILED);
        v.put("error_code", err);
        try {
            c.getContentResolver().update(uri, v, null, null);
        } catch (Exception ignored) {
        }
    }

    static void markStatus(Context c, Uri uri, int status) {
        if (uri == null) return;
        ContentValues v = new ContentValues();
        v.put("status", status);
        try {
            c.getContentResolver().update(uri, v, null, null);
        } catch (Exception ignored) {
        }
    }

    /** Получатели из sms:/smsto: (через запятую или точку с запятой, без ?body=). */
    static List<String> addressesOf(Uri u) {
        List<String> out = new ArrayList<>();
        if (u == null) return out;
        String s = u.getSchemeSpecificPart();
        if (s == null) return out;
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        for (String a : s.split("[,;]")) {
            a = a.trim();
            if (!a.isEmpty()) out.add(a);
        }
        return out;
    }

    /** Текст из ?body= в sms:-ссылке. */
    static String bodyOf(Uri u) {
        if (u == null) return null;
        String s = u.getSchemeSpecificPart();
        if (s == null) return null;
        int q = s.indexOf("?body=");
        return q >= 0 ? s.substring(q + 6) : null;
    }
}
