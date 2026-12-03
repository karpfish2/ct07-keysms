package io.github.keysms;

import android.content.Context;
import android.content.SharedPreferences;

/** Настройки: тема, шрифт, SIM для отправки, отчёты о доставке, звук; черновики бесед. */
final class Prefs {
    static final float[] FONT = {0.88f, 1f, 1.12f, 1.25f};

    int seed, font = 1;
    int sim;              // 0 — спрашивать, 1.. — номер SIM
    boolean dark, delivery, sound = true, vibrate = true;
    private final SharedPreferences sp, drafts;

    Prefs(Context c) {
        sp = c.getSharedPreferences("sms", Context.MODE_PRIVATE);
        drafts = c.getSharedPreferences("drafts", Context.MODE_PRIVATE);
        seed = sp.getInt("seed", ThemeColors.defaultSeed(c, 0));
        if (seed < 0 || seed >= ThemeColors.SEEDS.length) seed = 0;
        font = sp.getInt("font", 1);
        if (font < 0 || font >= FONT.length) font = 1;
        dark = sp.getBoolean("dark", false);
        sim = sp.getInt("sim", 0);
        delivery = sp.getBoolean("delivery", false);
        sound = sp.getBoolean("sound", true);
        vibrate = sp.getBoolean("vibrate", true);
    }

    void save() {
        sp.edit().putInt("seed", seed).putInt("font", font).putBoolean("dark", dark).putInt("sim", sim)
                .putBoolean("delivery", delivery).putBoolean("sound", sound).putBoolean("vibrate", vibrate).apply();
    }

    ThemeColors theme() {
        return ThemeColors.from(ThemeColors.SEEDS[seed], dark);
    }

    /** Черновик хранится по ключу беседы (номера получателей), а не по thread_id: у новой беседы его ещё нет. */
    String draft(String key) {
        return key == null ? null : drafts.getString(key, null);
    }

    void draft(String key, String text) {
        if (key == null) return;
        if (text == null || text.trim().isEmpty()) drafts.edit().remove(key).apply();
        else drafts.edit().putString(key, text).apply();
    }
}
