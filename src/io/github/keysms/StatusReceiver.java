package io.github.keysms;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.telephony.SmsMessage;

/** Результат отправки (каждая часть) и отчёт о доставке (последняя часть). */
public final class StatusReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, final Intent i) {
        final Context c = ctx.getApplicationContext();
        final int rc = getResultCode();
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    handle(c, i, rc);
                } finally {
                    pr.finish();
                }
            }
        }).start();
    }

    private static void handle(Context c, Intent i, int rc) {
        Uri uri = i.getData();
        String addr = i.getStringExtra(Sender.EXTRA_ADDR);
        if (Sender.ACTION_SENT.equals(i.getAction())) {
            if (rc == Activity.RESULT_OK) {
                if (i.getBooleanExtra(Sender.EXTRA_LAST, true)) Sender.markSent(c, uri);
            } else {
                Sender.markFailed(c, uri, rc);
                Notifier.failed(c, addr);
            }
        } else if (Sender.ACTION_DELIVERED.equals(i.getAction())) {
            int status = Sender.STATUS_COMPLETE;
            try {
                byte[] pdu = i.getByteArrayExtra("pdu");
                String fmt = i.getStringExtra("format");
                SmsMessage m = fmt != null ? SmsMessage.createFromPdu(pdu, fmt) : SmsMessage.createFromPdu(pdu);
                int st = m.getStatus();
                // TP-Status (3GPP 23.040): 0x00–0x1F доставлено, 0x20–0x3F ещё пытается, 0x40+ не доставлено
                status = st >= 0x40 ? Sender.STATUS_FAILED : st >= 0x20 ? Sender.STATUS_PENDING : Sender.STATUS_COMPLETE;
            } catch (Exception ignored) {
            }
            Sender.markStatus(c, uri, status);
        }
    }
}
