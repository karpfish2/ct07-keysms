package io.github.keysms;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.PhoneLookup;
import android.provider.Telephony;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/** Провайдер SMS и контакты. Методы с запросами — из рабочего потока. */
final class Store {
    static final Uri CONVS = Uri.parse("content://mms-sms/conversations?simple=true");
    static final Uri CANON = Uri.parse("content://mms-sms/canonical-addresses");
    static final Uri ALL = Uri.parse("content://mms-sms/");
    static final Uri SMS = Telephony.Sms.CONTENT_URI;

    private Store() {}

    /** Беседа (thread). */
    static final class Conv {
        long id, date;
        int unread, count;
        boolean error;
        String name, snippet, key, t9 = "", digits = "";
        String draft; // заполняет активити из Prefs
        final List<String> addrs = new ArrayList<>();
    }

    /** Сообщение беседы. */
    static final class Msg {
        long id, date, sent;
        int type, status = -1, sub = -1, error;
        boolean read;
        String body = "", address = "";

        boolean out() {
            return type != Telephony.Sms.MESSAGE_TYPE_INBOX;
        }
    }

    /** Номер контакта. */
    static final class Num {
        long contactId;
        String name, number, label, key, digits;
    }

    /** Ключ номера: последние 9 цифр (8 9xx… и +7 9xx… совпадут); буквенный отправитель — как есть. */
    static String key(String number) {
        if (number == null) return "";
        String d = T9.digitsOf(number);
        if (d.length() < 3) return number.trim().toLowerCase();
        return d.length() > 9 ? d.substring(d.length() - 9) : d;
    }

    /** Ключ беседы (для черновиков и поиска беседы по получателям). */
    static String convKey(List<String> addrs) {
        List<String> k = new ArrayList<>(addrs.size());
        for (String a : addrs) k.add(key(a));
        Collections.sort(k);
        StringBuilder sb = new StringBuilder();
        for (String s : k) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s);
        }
        return sb.toString();
    }

    static String nz(String s) {
        return s == null ? "" : s;
    }

    // ---------------- контакты ----------------

    static List<Num> loadNumbers(ContentResolver cr) {
        List<Num> out = new ArrayList<>();
        Cursor c = null;
        try {
            c = cr.query(Phone.CONTENT_URI, new String[]{Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER,
                    Phone.TYPE, Phone.LABEL}, null, null, Phone.DISPLAY_NAME + " COLLATE LOCALIZED ASC");
            if (c == null) return out;
            while (c.moveToNext()) {
                Num n = new Num();
                n.contactId = c.getLong(0);
                n.number = nz(c.getString(2));
                if (n.number.isEmpty()) continue;
                n.name = c.getString(1);
                if (n.name == null || n.name.isEmpty()) n.name = n.number;
                n.label = phoneType(c.isNull(3) ? 0 : c.getInt(3), c.getString(4));
                n.key = T9.key(n.name);
                n.digits = T9.digitsOf(n.number);
                out.add(n);
            }
        } catch (Exception ignored) {
            // нет права на контакты — показываем номера
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    static HashMap<String, Num> index(List<Num> nums) {
        HashMap<String, Num> m = new HashMap<>();
        for (Num n : nums) {
            String k = key(n.number);
            if (!k.isEmpty() && !m.containsKey(k)) m.put(k, n);
        }
        return m;
    }

    static String phoneType(int type, String label) {
        switch (type) {
            case Phone.TYPE_MOBILE: return "Мобильный";
            case Phone.TYPE_HOME: return "Домашний";
            case Phone.TYPE_WORK: return "Рабочий";
            case Phone.TYPE_MAIN: return "Основной";
            case Phone.TYPE_OTHER: return "Другой";
            case Phone.TYPE_CUSTOM: return label;
            default: return null;
        }
    }

    static String name(HashMap<String, Num> idx, String addr) {
        Num n = idx.get(key(addr));
        return n != null ? n.name : addr;
    }

    static String names(HashMap<String, Num> idx, List<String> addrs) {
        StringBuilder sb = new StringBuilder();
        for (String a : addrs) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(name(idx, a));
        }
        return sb.length() == 0 ? "Без номера" : sb.toString();
    }

    /** Имя по номеру без загрузки всех контактов (для уведомлений). */
    static String lookupName(Context ctx, String addr) {
        if (addr == null || addr.isEmpty()) return "Неизвестный";
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(addr)),
                    new String[]{PhoneLookup.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return addr;
    }

    // ---------------- беседы ----------------

    static List<Conv> loadConvs(ContentResolver cr, HashMap<String, Num> idx) {
        List<Conv> out = new ArrayList<>();
        HashMap<Long, String> canon = new HashMap<>();
        Cursor c = null;
        try {
            c = cr.query(CANON, new String[]{"_id", "address"}, null, null, null);
            while (c != null && c.moveToNext()) canon.put(c.getLong(0), nz(c.getString(1)));
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        HashMap<Long, Integer> unread = new HashMap<>();
        c = null;
        try {
            c = cr.query(SMS, new String[]{"thread_id"}, "read=0 AND type=1", null, null);
            while (c != null && c.moveToNext()) {
                Integer v = unread.get(c.getLong(0));
                unread.put(c.getLong(0), v == null ? 1 : v + 1);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        c = null;
        try {
            c = cr.query(CONVS, new String[]{"_id", "date", "message_count", "recipient_ids", "snippet", "error"},
                    null, null, "date DESC");
            while (c != null && c.moveToNext()) {
                Conv v = new Conv();
                v.id = c.getLong(0);
                v.date = c.getLong(1);
                v.count = c.getInt(2);
                if (v.count <= 0) continue; // пустые беседы (после удаления) не показываем
                String rid = c.getString(3);
                if (rid != null) {
                    for (String s : rid.trim().split(" +")) {
                        try {
                            String a = canon.get(Long.parseLong(s));
                            if (a != null && !a.isEmpty()) v.addrs.add(a);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                v.snippet = nz(c.getString(4)).replace('\n', ' ');
                v.error = !c.isNull(5) && c.getInt(5) != 0;
                Integer u = unread.get(v.id);
                v.unread = u == null ? 0 : u;
                v.name = names(idx, v.addrs);
                v.key = convKey(v.addrs);
                v.t9 = T9.key(v.name);
                StringBuilder dg = new StringBuilder();
                for (String a : v.addrs) dg.append(T9.digitsOf(a)).append(' ');
                v.digits = dg.toString();
                out.add(v);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    /** Последние limit сообщений беседы по возрастанию даты. */
    static List<Msg> loadMsgs(ContentResolver cr, long threadId, int limit) {
        List<Msg> out = new ArrayList<>();
        if (threadId <= 0) return out;
        String[] full = {"_id", "type", "body", "address", "date", "date_sent", "status", "read", "error_code", "sub_id"};
        Cursor c = null;
        try {
            try {
                c = cr.query(SMS, full, "thread_id=" + threadId + " AND type<>3", null, "date DESC LIMIT " + limit);
            } catch (Exception e) { // провайдер без sub_id
                String[] p = new String[full.length - 1];
                System.arraycopy(full, 0, p, 0, p.length);
                c = cr.query(SMS, p, "thread_id=" + threadId + " AND type<>3", null, "date DESC LIMIT " + limit);
            }
            if (c == null) return out;
            boolean sub = c.getColumnCount() > 9;
            while (c.moveToNext()) {
                Msg m = new Msg();
                m.id = c.getLong(0);
                m.type = c.getInt(1);
                m.body = nz(c.getString(2));
                m.address = nz(c.getString(3));
                m.date = c.getLong(4);
                m.sent = c.getLong(5);
                m.status = c.isNull(6) ? -1 : c.getInt(6);
                m.read = c.getInt(7) != 0;
                m.error = c.isNull(8) ? 0 : c.getInt(8);
                if (sub && !c.isNull(9)) m.sub = c.getInt(9);
                out.add(m);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        Collections.reverse(out);
        return out;
    }

    /** true, если что-то отмечено. */
    static boolean markRead(ContentResolver cr, long threadId) {
        if (threadId <= 0) return false;
        ContentValues v = new ContentValues();
        v.put("read", 1);
        v.put("seen", 1);
        try {
            return cr.update(SMS, v, "thread_id=" + threadId + " AND (read=0 OR seen=0)", null) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    static boolean deleteThread(ContentResolver cr, long threadId) {
        try {
            return cr.delete(ContentUris.withAppendedId(Telephony.Threads.CONTENT_URI, threadId), null, null) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    static boolean deleteMsg(ContentResolver cr, long id) {
        try {
            return cr.delete(ContentUris.withAppendedId(SMS, id), null, null) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    static long threadOf(ContentResolver cr, Uri msg) {
        if (msg == null) return -1;
        Cursor c = null;
        try {
            c = cr.query(msg, new String[]{"thread_id"}, null, null, null);
            if (c != null && c.moveToFirst()) return c.getLong(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return -1;
    }
}
