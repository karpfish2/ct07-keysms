package io.github.keysms;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Telephony;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

/** SMS класса 0 («флеш»): показывается сразу и не сохраняется. Левая софт — сохранить, OK/правая — закрыть. */
public final class FlashActivity extends Activity {
    private static final String E_ADDR = "addr", E_BODY = "body", E_SUB = "sub", E_SENT = "sent";
    private String addr, body, name;
    private int sub;
    private long sent;
    private FlashView view;
    private int downCode = -1;

    static void show(Context c, String addr, String body, int sub, long sent) {
        c.startActivity(new Intent(c, FlashActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(E_ADDR, addr).putExtra(E_BODY, body).putExtra(E_SUB, sub).putExtra(E_SENT, sent));
    }

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Prefs p = new Prefs(this);
        view = new FlashView(this, p.theme(), Prefs.FONT[p.font]);
        view.setFocusable(false);
        setContentView(view);
        getWindow().setStatusBarColor(view.t.surface);
        load(getIntent());
        Notifier.beep(this);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        load(i);
        Notifier.beep(this);
    }

    private void load(Intent i) {
        addr = Store.nz(i.getStringExtra(E_ADDR));
        body = Store.nz(i.getStringExtra(E_BODY));
        sub = i.getIntExtra(E_SUB, -1);
        sent = i.getLongExtra(E_SENT, System.currentTimeMillis());
        name = Store.lookupName(this, addr);
        view.title = name;
        view.body = body;
        view.when = Fmt.full(sent);
        view.layout = null;
        view.invalidate();
    }

    private void save() {
        ContentValues v = new ContentValues();
        v.put("address", addr);
        v.put("body", body);
        v.put("date", System.currentTimeMillis());
        v.put("date_sent", sent);
        v.put("read", 1);
        v.put("seen", 1);
        if (sub >= 0) v.put("sub_id", sub);
        try {
            getContentResolver().insert(Telephony.Sms.Inbox.CONTENT_URI, v);
        } catch (Exception e) {
            v.remove("sub_id");
            try {
                getContentResolver().insert(Telephony.Sms.Inbox.CONTENT_URI, v);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_POWER)
            return super.onKeyDown(code, e);
        if (e.getRepeatCount() == 0) downCode = code;
        if (code == KeyEvent.KEYCODE_DPAD_UP) view.scroll(-1);
        else if (code == KeyEvent.KEYCODE_DPAD_DOWN) view.scroll(1);
        return true;
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_POWER)
            return super.onKeyUp(code, e);
        boolean mine = code == downCode;
        downCode = -1;
        if (!mine) return true;
        switch (code) {
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                save();
                finish();
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                finish();
                break;
        }
        return true;
    }

    /** Карточка сообщения + бар софт-клавиш. */
    static final class FlashView extends View {
        final ThemeColors t;
        String title = "", body = "", when = "";
        StaticLayout layout;
        private float top;
        private final float d, sp;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG), bodyPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);

        FlashView(Context c, ThemeColors t, float scale) {
            super(c);
            this.t = t;
            DisplayMetrics dm = c.getResources().getDisplayMetrics();
            d = dm.density;
            sp = dm.scaledDensity * scale;
            bodyPaint.setTypeface(regular);
            bodyPaint.setTextSize(17 * sp);
        }

        private float softH() {
            return Math.max(28 * d, 15 * sp * 1.9f);
        }

        void scroll(int dir) {
            if (layout == null) return;
            float view = getHeight() - softH() - 70 * d;
            top = Math.max(0, Math.min(Math.max(0, layout.getHeight() - view), top + dir * view * 0.7f));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            c.drawColor(t.surface);
            float pad = 14 * d;
            text.setTypeface(medium);
            text.setTextSize(13 * sp);
            text.setColor(t.error);
            c.drawText("Флеш-сообщение (не сохранено)", pad, pad - text.ascent(), text);
            float y = pad + text.getFontSpacing() + 4 * d;
            text.setTextSize(18 * sp);
            text.setColor(t.onSurface);
            c.drawText(SmsView.fit(text, title, w - 2 * pad), pad, y - text.ascent(), text);
            y += text.getFontSpacing();
            text.setTypeface(regular);
            text.setTextSize(13 * sp);
            text.setColor(t.onSurfaceVariant);
            c.drawText(when, pad, y - text.ascent(), text);
            y += text.getFontSpacing() + 8 * d;
            if (layout == null) {
                layout = new StaticLayout(body, bodyPaint, (int) (w - 2 * pad), Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false);
            }
            bodyPaint.setColor(t.onSurface);
            float bottom = h - softH();
            c.save();
            c.clipRect(0, y, w, bottom);
            c.translate(pad, y - top);
            layout.draw(c);
            c.restore();
            fill.setColor(t.surfaceContainerHigh);
            c.drawRect(0, bottom, w, h, fill);
            text.setTypeface(medium);
            text.setTextSize(15 * sp);
            float base = bottom + softH() / 2 - (text.ascent() + text.descent()) / 2;
            text.setColor(t.onSurface);
            c.drawText("Сохранить", 10 * d, base, text);
            String r = "Закрыть";
            c.drawText(r, w - 10 * d - text.measureText(r), base, text);
            text.setColor(t.primary);
            c.drawText("OK", (w - text.measureText("OK")) / 2, base, text);
        }
    }
}
