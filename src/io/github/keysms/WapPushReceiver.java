package io.github.keysms;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * WAP push о новом MMS. Без этого приёмника приложение не может быть SMS по умолчанию,
 * но MMS мы не поддерживаем — только сообщаем, от кого оно пришло.
 * Отправителя достаём скрытым PduParser фреймворка (на API 23 рефлексия не ограничена).
 */
public final class WapPushReceiver extends BroadcastReceiver {
    private static final int M_NOTIFICATION_IND = 0x82;

    @Override
    public void onReceive(Context c, Intent i) {
        byte[] data = i.getByteArrayExtra("data");
        String from = null;
        boolean notifyInd = true;
        if (data != null) {
            try {
                Class<?> cls = Class.forName("com.google.android.mms.pdu.PduParser");
                Object parser;
                try {
                    Constructor<?> k = cls.getConstructor(byte[].class, boolean.class);
                    parser = k.newInstance(data, false);
                } catch (NoSuchMethodException e) {
                    parser = cls.getConstructor(byte[].class).newInstance((Object) data);
                }
                Object pdu = cls.getMethod("parse").invoke(parser);
                if (pdu != null) {
                    Method type = pdu.getClass().getMethod("getMessageType");
                    notifyInd = ((Integer) type.invoke(pdu)) == M_NOTIFICATION_IND;
                    Object enc = pdu.getClass().getMethod("getFrom").invoke(pdu);
                    if (enc != null) from = (String) enc.getClass().getMethod("getString").invoke(enc);
                }
            } catch (Throwable ignored) {
            }
        }
        if (from != null) {
            int slash = from.indexOf("/TYPE=");
            if (slash > 0) from = from.substring(0, slash);
        }
        if (notifyInd) Notifier.mms(c.getApplicationContext(), from);
    }
}
