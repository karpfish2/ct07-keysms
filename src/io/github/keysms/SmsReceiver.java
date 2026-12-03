package io.github.keysms;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.Telephony;
import android.telephony.SmsMessage;

/**
 * Входящие SMS (SMS_DELIVER приходит только приложению по умолчанию, и записать его в провайдер — наша задача).
 * Склеиваем части, пишем в inbox, показываем уведомление. Класс 0 — сразу на экран, без сохранения.
 */
public final class SmsReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, final Intent i) {
        final Context c = ctx.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    handle(c, i);
                } catch (Exception ignored) {
                } finally {
                    pr.finish();
                }
            }
        }).start();
    }

    private static void handle(Context c, Intent i) {
        SmsMessage[] msgs = Telephony.Sms.Intents.getMessagesFromIntent(i);
        if (msgs == null || msgs.length == 0 || msgs[0] == null) return;
        SmsMessage m0 = msgs[0];
        StringBuilder body = new StringBuilder();
        for (SmsMessage m : msgs) {
            if (m == null) continue;
            String s = m.getDisplayMessageBody();
            if (s != null) body.append(s);
        }
        String addr = m0.getDisplayOriginatingAddress();
        if (addr == null) addr = "";
        int sub = i.getIntExtra("subscription", -1);
        long sentAt = m0.getTimestampMillis();

        if (m0.getMessageClass() == SmsMessage.MessageClass.CLASS_0) {
            FlashActivity.show(c, addr, body.toString(), sub, sentAt);
            return;
        }

        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put("address", addr);
        v.put("body", body.toString());
        v.put("date", System.currentTimeMillis());
        v.put("date_sent", sentAt);
        v.put("read", 0);
        v.put("seen", 0);
        v.put("protocol", m0.getProtocolIdentifier());
        v.put("reply_path_present", m0.isReplyPathPresent() ? 1 : 0);
        String sc = m0.getServiceCenterAddress();
        if (sc != null) v.put("service_center", sc);
        String subj = m0.getPseudoSubject();
        if (subj != null && !subj.isEmpty()) v.put("subject", subj);
        if (sub >= 0) v.put("sub_id", sub);

        Uri uri = m0.isReplace() ? replace(cr, addr, m0.getProtocolIdentifier(), v) : null;
        if (uri == null) {
            try {
                uri = cr.insert(Telephony.Sms.Inbox.CONTENT_URI, v);
            } catch (Exception e) {
                v.remove("sub_id");
                uri = cr.insert(Telephony.Sms.Inbox.CONTENT_URI, v);
            }
        }
        long tid = Store.threadOf(cr, uri);
        if (tid > 0 && tid == SmsActivity.visibleThread) Notifier.beep(c);
        else Notifier.update(c, true);
    }

    /** «Замещающее» SMS (TP-PID 0x41–0x47): заменить прежнее от того же отправителя с тем же PID. */
    private static Uri replace(ContentResolver cr, String addr, int pid, ContentValues v) {
        Cursor c = null;
        try {
            c = cr.query(Telephony.Sms.Inbox.CONTENT_URI, new String[]{"_id"}, "address=? AND protocol=?",
                    new String[]{addr, String.valueOf(pid)}, null);
            if (c != null && c.moveToFirst()) {
                Uri u = ContentUris.withAppendedId(Store.SMS, c.getLong(0));
                cr.update(u, v, null, null);
                return u;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }
}
