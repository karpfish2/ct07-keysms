package io.github.keysms;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.os.Vibrator;

import java.util.LinkedHashMap;
import java.util.Map;

/** Уведомления: новые сообщения (одно на все беседы), «не отправлено», «пришло MMS». */
final class Notifier {
    static final int ID_NEW = 1, ID_FAIL = 2, ID_MMS = 3;
    static final String EXTRA_THREAD = "thread", EXTRA_ADDR = "addr";
    private static final int COLOR = 0xFF0B57D0;

    private Notifier() {}

    private static final class Unread {
        long thread, date;
        String addr, body;
        int count;
    }

    /**
     * Пересобрать уведомление о непрочитанных. alert — со звуком/вибрацией (пришло новое).
     * Беседа, открытая сейчас на экране, в уведомление не попадает.
     */
    static synchronized void update(Context c, boolean alert) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        LinkedHashMap<Long, Unread> by = new LinkedHashMap<>();
        int total = 0;
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(Store.SMS, new String[]{"thread_id", "address", "body", "date"},
                    "read=0 AND type=1", null, "date DESC LIMIT 100");
            while (cur != null && cur.moveToNext()) {
                long t = cur.getLong(0);
                if (t == SmsActivity.visibleThread) continue;
                Unread u = by.get(t);
                if (u == null) {
                    u = new Unread();
                    u.thread = t;
                    u.addr = Store.nz(cur.getString(1));
                    u.body = Store.nz(cur.getString(2));
                    u.date = cur.getLong(3);
                    by.put(t, u);
                }
                u.count++;
                total++;
            }
        } catch (Exception ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        if (by.isEmpty()) {
            nm.cancel(ID_NEW);
            return;
        }
        Prefs p = new Prefs(c);
        Notification.Builder b = base(c);
        Unread first = by.values().iterator().next();
        String firstName = Store.lookupName(c, first.addr);
        Intent open = new Intent(c, SmsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (by.size() == 1) {
            open.putExtra(EXTRA_THREAD, first.thread).putExtra(EXTRA_ADDR, first.addr);
            b.setContentTitle(firstName).setContentText(first.body).setStyle(new Notification.BigTextStyle().bigText(first.body));
            if (first.count > 1) b.setNumber(first.count);
        } else {
            Notification.InboxStyle st = new Notification.InboxStyle();
            StringBuilder who = new StringBuilder();
            int k = 0;
            for (Map.Entry<Long, Unread> e : by.entrySet()) {
                Unread u = e.getValue();
                String n = k == 0 ? firstName : Store.lookupName(c, u.addr);
                if (k < 6) st.addLine(n + ": " + u.body);
                if (who.length() > 0) who.append(", ");
                who.append(n);
                k++;
            }
            String title = total + " " + plural(total, "новое сообщение", "новых сообщения", "новых сообщений");
            st.setBigContentTitle(title);
            b.setContentTitle(title).setContentText(who).setStyle(st).setNumber(total);
        }
        b.setWhen(first.date).setContentIntent(PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_UPDATE_CURRENT));
        if (alert) {
            int def = Notification.DEFAULT_LIGHTS;
            if (p.sound) def |= Notification.DEFAULT_SOUND;
            if (p.vibrate) def |= Notification.DEFAULT_VIBRATE;
            b.setDefaults(def).setPriority(Notification.PRIORITY_HIGH).setTicker(firstName + ": " + first.body);
        } else {
            b.setOnlyAlertOnce(true).setDefaults(Notification.DEFAULT_LIGHTS);
        }
        nm.notify(ID_NEW, b.build());
    }

    /** Новое сообщение в беседе, которая открыта на экране: только короткий сигнал. */
    static void beep(Context c) {
        Prefs p = new Prefs(c);
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        int mode = am.getRingerMode();
        if (p.sound && mode == AudioManager.RINGER_MODE_NORMAL) {
            try {
                Ringtone r = RingtoneManager.getRingtone(c, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION));
                if (r != null) {
                    r.setStreamType(AudioManager.STREAM_NOTIFICATION);
                    r.play();
                }
            } catch (Exception ignored) {
            }
        }
        if (p.vibrate && mode != AudioManager.RINGER_MODE_SILENT) {
            try {
                ((Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE)).vibrate(150);
            } catch (Exception ignored) {
            }
        }
    }

    static void failed(Context c, String addr) {
        String name = Store.lookupName(c, addr);
        Intent open = new Intent(c, SmsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (addr != null) open.putExtra(EXTRA_ADDR, addr);
        Notification.Builder b = base(c).setContentTitle("Сообщение не отправлено")
                .setContentText(name + " · откройте, чтобы повторить")
                .setDefaults(Notification.DEFAULT_ALL)
                .setContentIntent(PendingIntent.getActivity(c, 2, open, PendingIntent.FLAG_UPDATE_CURRENT));
        ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).notify(ID_FAIL, b.build());
    }

    static void mms(Context c, String from) {
        String name = from == null ? "неизвестного отправителя" : Store.lookupName(c, from);
        Notification.Builder b = base(c).setContentTitle("Пришло MMS")
                .setContentText("От: " + name + ". MMS не поддерживаются")
                .setDefaults(Notification.DEFAULT_ALL)
                .setContentIntent(PendingIntent.getActivity(c, 3,
                        new Intent(c, SmsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_UPDATE_CURRENT));
        ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).notify(ID_MMS, b.build());
    }

    static void cancel(Context c, int id) {
        ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(id);
    }

    private static Notification.Builder base(Context c) {
        return new Notification.Builder(c)
                .setSmallIcon(R.drawable.ic_stat_sms)
                .setColor(COLOR)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setShowWhen(true)
                .setAutoCancel(true);
    }

    static String plural(int n, String one, String few, String many) {
        int m10 = n % 10, m100 = n % 100;
        if (m10 == 1 && m100 != 11) return one;
        if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return few;
        return many;
    }
}
