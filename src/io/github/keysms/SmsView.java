package io.github.keysms;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.provider.Telephony;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.DisplayMetrics;
import android.view.View;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/**
 * Весь экран «Сообщений» — один View: список бесед, беседа (пузыри + поле ответа), новое сообщение;
 * поверх — панель-список, бар софт-клавиш, всплывашка. Состояние меняет SmsActivity.
 */
final class SmsView extends View {
    static final int LIST = 0, THREAD = 1, NEW = 2;
    static final int GREEN = 0xFF34A853;
    private static final int[] AVATAR = {0xFF4F6BED, 0xFF0B8043, 0xFFD93025, 0xFFE37400, 0xFF8E44AD, 0xFF00897B,
            0xFFC2185B, 0xFF5D4037};

    /** Выдвижная панель-список. */
    static final class Sheet {
        String title;
        String[] main = new String[0], value;
        boolean[] adjust;
        int[] ids;
        int sel, top, kind;

        int size() {
            return main.length;
        }
    }

    ThemeColors t;
    int screen;
    boolean noAccess, notDefault, loaded;
    Sheet sheet;

    // список бесед
    List<Store.Conv> shown = Collections.emptyList();
    int sel;
    String query = "";

    // беседа
    String title = "";
    List<Store.Msg> msgs = Collections.emptyList();
    int tsel;                       // == msgs.size() — поле ответа
    String draft = "";
    boolean inputOpen;
    float inputTop;
    String counter = "";
    HashMap<Integer, String> sims;  // подписи SIM, если их больше одной

    // новое сообщение
    String recips = "", typed = "", fwd;
    List<Store.Num> sugg = Collections.emptyList();
    int suggSel = -1;

    final float d;
    float sp;
    private final float baseSp;
    private float fontScale = 1f;
    private String snack;
    private float listTop, scroll;

    // раскладка беседы
    private final HashMap<Long, StaticLayout> lay = new HashMap<>();
    private float[] itemTop = new float[0], itemH = new float[0], sepH = new float[0];
    private float total;
    private int layW = -1;
    private List<Store.Msg> layFor;
    private boolean layDirty = true;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint body = new TextPaint(Paint.ANTI_ALIAS_FLAG); // только для StaticLayout (размер не меняем)
    private final Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final RectF r = new RectF();
    private final Path p = new Path();

    private final Runnable hideSnack = new Runnable() {
        @Override
        public void run() {
            snack = null;
            invalidate();
        }
    };

    SmsView(Context c) {
        super(c);
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        d = dm.density;
        baseSp = dm.scaledDensity;
        sp = baseSp;
        body.setTypeface(regular);
        body.setTextSize(15 * sp);
    }

    void setFontScale(float s) {
        fontScale = s;
        sp = baseSp * s;
        body.setTextSize(15 * sp);
        lay.clear();
        layDirty = true;
        invalidate();
    }

    void showSnack(String s) {
        snack = s;
        removeCallbacks(hideSnack);
        postDelayed(hideSnack, 2400);
        invalidate();
    }

    void resetScroll() {
        listTop = 0;
        scroll = 0;
    }

    /** Новый список сообщений беседы. keepSel — сохранить выделенное сообщение (по id), иначе к полю ответа. */
    void setMsgs(List<Store.Msg> list, boolean keepSel) {
        long selId = !keepSel || tsel >= msgs.size() ? -1 : msgs.get(tsel).id;
        msgs = list;
        layDirty = true;
        int ns = list.size();
        if (selId >= 0) {
            for (int k = 0; k < list.size(); k++) if (list.get(k).id == selId) { ns = k; break; }
        }
        tsel = ns;
    }

    int listCount() {
        return shown.size() + (newRow() ? 1 : 0);
    }

    boolean newRow() {
        return query.isEmpty();
    }

    /** Беседа в строке списка или null для «Новое сообщение». */
    Store.Conv convAt(int row) {
        int k = newRow() ? row - 1 : row;
        return k >= 0 && k < shown.size() ? shown.get(k) : null;
    }

    int pageRows() {
        return Math.max(1, (int) ((getHeight() - softH() - headH()) / rowH()));
    }

    // ---------------- размеры и текст ----------------

    float softH() {
        return Math.max(28 * d, 15 * sp * 1.9f);
    }

    float headH() {
        return Math.max(30 * d, 15 * sp * 2.1f);
    }

    float rowH() {
        return Math.max(40 * d, (16 + 13) * sp * 1.45f);
    }

    private float bannerH() {
        return notDefault && screen == LIST ? Math.max(22 * d, 13 * sp * 1.8f) : 0;
    }

    private float replyH() {
        return Math.max(34 * d, 15 * sp * 2.3f);
    }

    private float metaH() {
        return 11 * sp * 1.5f;
    }

    float counterH() {
        return 12 * sp * 1.6f;
    }

    private float mid(float cy) {
        return cy - (text.ascent() + text.descent()) / 2;
    }

    private void set(Typeface tf, float size, int color) {
        text.setTypeface(tf);
        text.setTextSize(size);
        text.setColor(color);
    }

    private void center(Canvas c, String s, float cx, float base) {
        c.drawText(s, cx - text.measureText(s) / 2, base, text);
    }

    private String fit(String s, float max) {
        return fit(text, s, max);
    }

    static String fit(TextPaint text, String s, float max) {
        if (s == null) return "";
        if (text.measureText(s) <= max) return s;
        while (s.length() > 1 && text.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    /** Хвост строки, если не влезает: «…, Пётр». */
    private String fitEnd(String s, float max) {
        if (text.measureText(s) <= max) return s;
        while (s.length() > 1 && text.measureText("…" + s) > max) s = s.substring(1);
        return "…" + s;
    }

    static String initial(String name) {
        if (name == null) return "#";
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (Character.isLetter(ch)) return String.valueOf(Character.toUpperCase(ch));
        }
        return "#";
    }

    static int avatarColor(String name) {
        int h = name == null ? 0 : name.hashCode();
        return AVATAR[((h % AVATAR.length) + AVATAR.length) % AVATAR.length];
    }

    // ---------------- отрисовка ----------------

    @Override
    protected void onDraw(Canvas c) {
        if (t == null) return;
        int w = getWidth(), h = getHeight();
        c.drawColor(t.surface);
        float bottom = h - softH();
        if (noAccess) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            center(c, "Нет доступа к SMS", w / 2f, mid(bottom * 0.4f));
            center(c, "OK — разрешить", w / 2f, mid(bottom * 0.4f) + text.getFontSpacing() * 1.4f);
        } else {
            switch (screen) {
                case LIST: drawList(c, w, bottom); break;
                case THREAD: drawThread(c, w, bottom); break;
                default: drawNew(c, w, bottom);
            }
        }
        if (sheet != null) {
            fill.setColor(t.scrim);
            c.drawRect(0, 0, w, h, fill);
            drawSheet(c, w, h, softH(), sheet);
        }
        drawSoftBar(c, w, h);
        if (snack != null) drawSnack(c, w, h);
    }

    private void drawHeader(Canvas c, int w, String s, int color) {
        set(medium, 17 * sp, color);
        c.drawText(fit(s, w - 24 * d), 12 * d, mid(headH() / 2), text);
    }

    // ---------------- список бесед ----------------

    private void drawList(Canvas c, int w, float bottom) {
        if (query.isEmpty()) drawHeader(c, w, "Сообщения", t.onSurface);
        else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < query.length(); i++) {
                if (i > 0) sb.append(' ');
                sb.append(T9.letters(query.charAt(i)));
            }
            drawHeader(c, w, "Поиск: " + sb, t.primary);
        }
        float y0 = headH();
        if (notDefault) {
            float bh = bannerH();
            set(medium, 13 * sp, t.error);
            c.drawText(fit("Не основное приложение SMS · Меню", w - 24 * d), 12 * d, mid(y0 + bh / 2), text);
            y0 += bh;
        }
        if (!loaded) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            center(c, "Загрузка…", w / 2f, mid((y0 + bottom) / 2));
            return;
        }
        int n = listCount();
        if (n == 0) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            center(c, "Ничего не найдено", w / 2f, mid((y0 + bottom) / 2));
            return;
        }
        float rh = rowH(), view = bottom - y0;
        if (sel >= n) sel = n - 1;
        if (sel < 0) sel = 0;
        listTop = scrollTo(listTop, sel * rh, rh, view);
        c.save();
        c.clipRect(0, y0, w, bottom);
        float y = y0 - listTop;
        for (int i = 0; i < n; i++, y += rh) {
            if (y + rh < y0 || y > bottom) continue;
            boolean s = i == sel;
            if (s) {
                fill.setColor(t.primaryContainer);
                r.set(6 * d, y + 1.5f * d, w - 6 * d, y + rh - 1.5f * d);
                c.drawRoundRect(r, 14 * d, 14 * d, fill);
            }
            int fg = s ? t.onPrimaryContainer : t.onSurface, fgv = s ? t.onPrimaryContainer : t.onSurfaceVariant;
            float ar = Math.min(rh * 0.34f, 15 * d), ax = 14 * d + ar, cy = y + rh / 2, tx = ax + ar + 10 * d;
            Store.Conv v = convAt(i);
            if (v == null) { // «Новое сообщение»
                fill.setColor(t.primary);
                c.drawCircle(ax, cy, ar, fill);
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(2 * d);
                stroke.setStrokeCap(Paint.Cap.ROUND);
                stroke.setColor(t.onPrimary);
                c.drawLine(ax - ar * 0.45f, cy, ax + ar * 0.45f, cy, stroke);
                c.drawLine(ax, cy - ar * 0.45f, ax, cy + ar * 0.45f, stroke);
                set(medium, 16 * sp, fg);
                c.drawText("Новое сообщение", tx, mid(cy), text);
                continue;
            }
            fill.setColor(avatarColor(v.name));
            c.drawCircle(ax, cy, ar, fill);
            set(medium, ar * 1.05f, 0xFFFFFFFF);
            center(c, v.addrs.size() > 1 ? String.valueOf(v.addrs.size()) : initial(v.name), ax, mid(cy));
            set(regular, 13 * sp, v.unread > 0 && !s ? t.primary : fgv);
            String when = Fmt.when(v.date);
            float ww = text.measureText(when);
            c.drawText(when, w - 14 * d - ww, cy - 1.5f * d, text);
            float right = w - 14 * d - ww - 8 * d;
            set(v.unread > 0 ? medium : regular, 16 * sp, fg);
            c.drawText(fit(v.name, right - tx), tx, cy - 1.5f * d, text);
            set(regular, 13 * sp, fgv);
            float base2 = cy + 1.5f * d - text.ascent();
            float bcy = base2 + (text.ascent() + text.descent()) / 2; // центр второй строки
            float sx = tx, sRight = w - 14 * d;
            if (v.unread > 0) {
                set(medium, 11 * sp, t.onPrimary);
                String num = v.unread > 99 ? "99+" : String.valueOf(v.unread);
                float bw = Math.max(16 * d, text.measureText(num) + 9 * d), bh = 15 * d;
                r.set(sRight - bw, bcy - bh / 2, sRight, bcy + bh / 2);
                fill.setColor(s ? t.onPrimaryContainer : t.primary);
                c.drawRoundRect(r, bh / 2, bh / 2, fill);
                text.setColor(s ? t.primaryContainer : t.onPrimary);
                center(c, num, r.centerX(), mid(bcy));
                sRight -= bw + 6 * d;
            }
            String prefix = null;
            int prefixColor = 0;
            String snip = v.snippet;
            if (v.draft != null) { prefix = "Черновик: "; prefixColor = s ? fg : t.error; snip = v.draft.replace('\n', ' '); }
            else if (v.error) { prefix = "Не отправлено · "; prefixColor = s ? fg : t.error; }
            if (prefix != null) {
                set(medium, 13 * sp, prefixColor);
                c.drawText(prefix, sx, base2, text);
                sx += text.measureText(prefix);
            }
            set(regular, 13 * sp, v.unread > 0 ? fg : fgv);
            c.drawText(fit(snip, sRight - sx), sx, base2, text);
        }
        c.restore();
        drawScrollbar(c, w, y0, view, n * rh, listTop);
    }

    private static float scrollTo(float top, float selTop, float selH, float view) {
        if (selTop - top < 0) top = selTop;
        if (selTop + selH - top > view) top = selTop + selH - view;
        return Math.max(0, top);
    }

    private void drawScrollbar(Canvas c, int w, float y0, float view, float totalH, float top) {
        if (totalH <= view) return;
        float th = Math.max(12 * d, view * view / totalH), ty = y0 + (view - th) * Math.min(1, top / (totalH - view));
        fill.setColor(t.outlineVariant);
        r.set(w - 3.5f * d, ty, w - 1 * d, ty + th);
        c.drawRoundRect(r, 1.5f * d, 1.5f * d, fill);
    }

    // ---------------- беседа ----------------

    private float bubbleMax(int w) {
        return w * 0.8f - 20 * d;
    }

    private StaticLayout layoutOf(Store.Msg m, int w) {
        StaticLayout l = lay.get(m.id);
        if (l == null) {
            String s = m.body.isEmpty() ? " " : m.body;
            l = new StaticLayout(s, body, (int) bubbleMax(w), Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false);
            lay.put(m.id, l);
        }
        return l;
    }

    private void ensureLayout(int w) {
        if (w <= 0) return;
        if (!layDirty && layW == w && layFor == msgs) return;
        if (layW != w) lay.clear();
        layW = w;
        layFor = msgs;
        layDirty = false;
        int n = msgs.size();
        itemTop = new float[n + 1];
        itemH = new float[n + 1];
        sepH = new float[n + 1];
        float y = 4 * d, sep = 12 * sp * 1.9f, pad = 7 * d, gap = 5 * d;
        HashMap<Long, StaticLayout> keep = new HashMap<>();
        for (int k = 0; k < n; k++) {
            Store.Msg m = msgs.get(k);
            boolean newDay = k == 0 || !Fmt.sameDay(msgs.get(k - 1).date, m.date);
            StaticLayout l = layoutOf(m, w);
            keep.put(m.id, l);
            itemTop[k] = y;
            sepH[k] = newDay ? sep : 0;
            itemH[k] = sepH[k] + l.getHeight() + 2 * pad + metaH() + gap;
            y += itemH[k];
        }
        lay.clear();
        lay.putAll(keep); // кеш только для текущих сообщений
        itemTop[n] = y;
        itemH[n] = replyH() + 8 * d;
        total = y + itemH[n];
    }

    private float threadTop() {
        return headH();
    }

    private float threadBottom() {
        float b = getHeight() - softH();
        if (inputOpen && inputTop > 0) b = inputTop - counterH();
        return b;
    }

    /** Высота содержимого беседы без поля ответа, если открыт ввод. */
    private float contentTotal() {
        return inputOpen ? itemTop[itemTop.length - 1] : total;
    }

    private void clampScroll() {
        float view = threadBottom() - threadTop();
        float max = Math.max(0, contentTotal() - view);
        if (inputOpen || tsel >= msgs.size()) scroll = max; // поле ответа (или ввод) — всегда снизу
        if (scroll > max) scroll = max;
        if (scroll < 0) scroll = 0;
    }

    /** ↑/↓ в беседе: длинное сообщение сначала прокручивается, потом выделение переходит дальше. */
    void threadMove(int dir) {
        ensureLayout(getWidth());
        if (itemTop.length == 0) return;
        float view = threadBottom() - threadTop();
        int n = msgs.size();
        if (tsel > n) tsel = n;
        float top = itemTop[tsel] + sepH[tsel], bot = itemTop[tsel] + itemH[tsel];
        if (dir < 0) {
            if (tsel < n && top < scroll - 1) { scroll = Math.max(top, scroll - view * 0.7f); return; }
            if (tsel > 0) tsel--;
        } else {
            if (tsel < n && bot > scroll + view + 1) { scroll = Math.min(bot - view, scroll + view * 0.7f); return; }
            if (tsel < n) tsel++;
        }
        reveal(dir, view);
    }

    void threadEdge(boolean end) {
        ensureLayout(getWidth());
        tsel = end ? msgs.size() : 0;
        scroll = 0;
        if (end) clampScroll();
    }

    private void reveal(int dir, float view) {
        if (tsel >= msgs.size()) { clampScroll(); return; }
        float top = itemTop[tsel], bot = itemTop[tsel] + itemH[tsel];
        if (bot - top > view) scroll = dir > 0 ? top : bot - view;
        else if (top < scroll) scroll = top;
        else if (bot > scroll + view) scroll = bot - view;
    }

    private void drawThread(Canvas c, int w, float bottomBar) {
        drawHeader(c, w, title, t.onSurface);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1, d * 0.75f));
        stroke.setColor(t.outlineVariant);
        c.drawLine(0, headH() - 0.5f * d, w, headH() - 0.5f * d, stroke);
        ensureLayout(w);
        clampScroll();
        float y0 = threadTop(), bottom = threadBottom();
        // короткая беседа прижата к низу (поле ответа — над баром), как в мессенджерах
        float shift = Math.max(0, bottom - y0 - contentTotal());
        int n = msgs.size();
        c.save();
        c.clipRect(0, y0, w, bottom);
        if (n == 0) {
            set(regular, 14 * sp, t.onSurfaceVariant);
            center(c, loaded ? "Новая беседа" : "Загрузка…", w / 2f, mid(y0 + shift / 2));
        }
        float pad = 7 * d, padH = 10 * d;
        for (int k = 0; k < n; k++) {
            float top = y0 + shift + itemTop[k] - scroll;
            if (top > bottom || top + itemH[k] < y0) continue;
            Store.Msg m = msgs.get(k);
            if (sepH[k] > 0) {
                set(medium, 12 * sp, t.onSurfaceVariant);
                center(c, Fmt.day(m.date), w / 2f, mid(top + sepH[k] / 2));
                top += sepH[k];
            }
            StaticLayout l = layoutOf(m, w);
            float lw = 0;
            for (int li = 0; li < l.getLineCount(); li++) lw = Math.max(lw, l.getLineWidth(li));
            String meta = meta(m);
            boolean failed = m.type == Telephony.Sms.MESSAGE_TYPE_FAILED
                    || (m.type == Telephony.Sms.MESSAGE_TYPE_SENT && m.status == Sender.STATUS_FAILED);
            set(regular, 11 * sp, 0);
            float tickW = m.out() && !failed ? 16 * d : 0;
            float mw = text.measureText(meta) + tickW;
            float bw = Math.max(lw, mw) + 2 * padH, bh = l.getHeight() + 2 * pad + metaH();
            boolean out = m.out();
            float x = out ? w - 8 * d - bw : 8 * d;
            r.set(x, top, x + bw, top + bh);
            int bg = out ? t.primaryContainer : t.surfaceContainerHigh, fg = out ? t.onPrimaryContainer : t.onSurface;
            fill.setColor(bg);
            c.drawRoundRect(r, 14 * d, 14 * d, fill);
            boolean selMsg = k == tsel && !inputOpen && sheet == null;
            if (selMsg) {
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(2 * d);
                stroke.setColor(t.primary);
                c.drawRoundRect(r, 14 * d, 14 * d, stroke);
            }
            body.setColor(fg);
            c.save();
            c.translate(x + padH, top + pad);
            l.draw(c);
            c.restore();
            int mc = failed ? t.error : ThemeColors.withAlpha(fg, 0xB0);
            set(failed ? medium : regular, 11 * sp, mc);
            float mx = x + bw - padH - mw, my = top + bh - pad - metaH() / 2;
            c.drawText(meta, mx, mid(my), text);
            if (tickW > 0) drawTicks(c, m, x + bw - padH - tickW * 0.45f, my, mc);
        }
        // поле ответа
        if (!inputOpen) {
            float top = y0 + shift + itemTop[n] - scroll + 4 * d, rh = replyH();
            r.set(8 * d, top, w - 8 * d, top + rh);
            boolean s = tsel >= n && sheet == null;
            fill.setColor(t.surfaceContainerHighest);
            c.drawRoundRect(r, rh / 2, rh / 2, fill);
            if (s) {
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(2 * d);
                stroke.setColor(t.primary);
                c.drawRoundRect(r, rh / 2, rh / 2, stroke);
            }
            boolean empty = draft == null || draft.isEmpty();
            set(regular, 15 * sp, empty ? t.onSurfaceVariant : t.onSurface);
            String s1 = empty ? "Написать сообщение" : draft.replace('\n', ' ');
            c.drawText(fit(s1, w - 40 * d), 20 * d, mid(r.centerY()), text);
        }
        c.restore();
        if (inputOpen && inputTop > 0) {
            set(regular, 12 * sp, t.onSurfaceVariant);
            c.drawText(counter, w - 12 * d - text.measureText(counter), mid(inputTop - counterH() / 2), text);
            set(regular, 12 * sp, t.onSurfaceVariant);
            c.drawText(fit("Кому: " + title, w * 0.6f), 12 * d, mid(inputTop - counterH() / 2), text);
        } else {
            drawScrollbar(c, w, y0, bottom - y0, total, scroll);
        }
    }

    private String meta(Store.Msg m) {
        String s = Fmt.hm(m.date);
        if (sims != null && m.sub >= 0 && sims.containsKey(m.sub)) s = sims.get(m.sub) + " · " + s;
        switch (m.type) {
            case Telephony.Sms.MESSAGE_TYPE_OUTBOX:
            case Telephony.Sms.MESSAGE_TYPE_QUEUED:
                return s + " · отправка";
            case Telephony.Sms.MESSAGE_TYPE_FAILED:
                return "Не отправлено · " + s;
            case Telephony.Sms.MESSAGE_TYPE_SENT:
                if (m.status == Sender.STATUS_FAILED) return "Не доставлено · " + s;
                return s;
            default:
                return s;
        }
    }

    /** Галочки: одна — отправлено, две — доставлено, часики — отправляется. */
    private void drawTicks(Canvas c, Store.Msg m, float cx, float cy, int color) {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.4f * d);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(color);
        float u = d * 0.9f;
        if (m.type == Telephony.Sms.MESSAGE_TYPE_OUTBOX || m.type == Telephony.Sms.MESSAGE_TYPE_QUEUED) {
            c.drawCircle(cx, cy, 4.5f * u, stroke);
            c.drawLine(cx, cy, cx, cy - 3 * u, stroke);
            c.drawLine(cx, cy, cx + 2.2f * u, cy, stroke);
            return;
        }
        boolean two = m.status == Sender.STATUS_COMPLETE;
        p.reset();
        float x = two ? cx - 2.5f * u : cx;
        p.moveTo(x - 4 * u, cy);
        p.lineTo(x - 1.3f * u, cy + 2.8f * u);
        p.lineTo(x + 4 * u, cy - 3 * u);
        if (two) {
            p.moveTo(x + 1.7f * u, cy + 2.8f * u);
            p.lineTo(x + 9 * u, cy - 3 * u);
        }
        c.drawPath(p, stroke);
    }

    // ---------------- новое сообщение ----------------

    private void drawNew(Canvas c, int w, float bottom) {
        drawHeader(c, w, "Новое сообщение", t.onSurface);
        float pad = 12 * d, y = headH();
        set(regular, 14 * sp, t.onSurfaceVariant);
        String to = "Кому: ";
        float tw = text.measureText(to);
        c.drawText(to, pad, mid(y + 10 * d), text);
        set(medium, 14 * sp, recips.isEmpty() ? t.onSurfaceVariant : t.primary);
        c.drawText(fitEnd(recips.isEmpty() ? "—" : recips, w - 2 * pad - tw), pad + tw, mid(y + 10 * d), text);
        y += 22 * d;
        float lineH = 22 * sp * 1.4f;
        if (typed.isEmpty()) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            c.drawText(fit("Цифры — имя или номер", w - 2 * pad), pad, mid(y + lineH / 2), text);
        } else {
            set(light, 22 * sp, t.onSurface);
            String s = fitEnd(typed, w - 2 * pad - 6 * d);
            c.drawText(s, pad, mid(y + lineH / 2), text);
            float cx = pad + text.measureText(s) + 2 * d;
            fill.setColor(t.primary);
            c.drawRect(cx, y + lineH * 0.2f, cx + 1.5f * d, y + lineH * 0.8f, fill);
        }
        y += lineH;
        if (fwd != null) {
            set(regular, 12 * sp, t.onSurfaceVariant);
            c.drawText(fit("Текст: " + fwd.replace('\n', ' '), w - 2 * pad), pad, mid(y + 8 * d), text);
            y += 16 * d;
        }
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1, d));
        stroke.setColor(t.outlineVariant);
        c.drawLine(pad, y + 2 * d, w - pad, y + 2 * d, stroke);
        y += 4 * d;
        int n = sugg.size();
        if (n == 0) {
            set(regular, 13 * sp, t.onSurfaceVariant);
            String hint = !typed.isEmpty() ? "OK — добавить номер" : recips.isEmpty() ? "Левая софт — контакты" : "OK — к тексту";
            center(c, hint, w / 2f, mid(y + 16 * d));
            return;
        }
        float rh = rowH(), view = bottom - y;
        if (suggSel >= 0) listTop = scrollTo(listTop, suggSel * rh, rh, view);
        else listTop = 0;
        c.save();
        c.clipRect(0, y, w, bottom);
        float yy = y - listTop;
        for (int i = 0; i < n; i++, yy += rh) {
            if (yy + rh < y || yy > bottom) continue;
            Store.Num s = sugg.get(i);
            boolean on = i == suggSel;
            if (on) {
                fill.setColor(t.primaryContainer);
                r.set(6 * d, yy + 1.5f * d, w - 6 * d, yy + rh - 1.5f * d);
                c.drawRoundRect(r, 14 * d, 14 * d, fill);
            }
            int fg = on ? t.onPrimaryContainer : t.onSurface, fgv = on ? t.onPrimaryContainer : t.onSurfaceVariant;
            float ar = Math.min(rh * 0.34f, 15 * d), ax = 14 * d + ar, cy = yy + rh / 2, tx = ax + ar + 10 * d;
            fill.setColor(avatarColor(s.name));
            c.drawCircle(ax, cy, ar, fill);
            set(medium, ar * 1.05f, 0xFFFFFFFF);
            center(c, initial(s.name), ax, mid(cy));
            set(medium, 16 * sp, fg);
            c.drawText(fit(s.name, w - 14 * d - tx), tx, cy - 1.5f * d, text);
            set(regular, 13 * sp, fgv);
            c.drawText(fit((s.label != null ? s.label + " · " : "") + s.number, w - 14 * d - tx), tx,
                    cy + 1.5f * d - text.ascent(), text);
        }
        c.restore();
        drawScrollbar(c, w, y, view, n * rh, listTop);
    }

    // ---------------- бар, панель, всплывашка ----------------

    private void drawSoftBar(Canvas c, int w, int h) {
        float softH = softH(), top = h - softH;
        boolean raised = sheet != null || inputOpen || screen == NEW;
        fill.setColor(raised ? t.surfaceContainerHigh : t.surface);
        c.drawRect(0, top, w, h, fill);
        String left, center, right;
        if (sheet != null) {
            left = ""; center = sheet.size() > 0 ? "Выбрать" : ""; right = "Назад";
        } else if (noAccess) {
            left = ""; center = "Разрешить"; right = "Выход";
        } else if (inputOpen) {
            left = "Скрыть"; center = "Отправить"; right = counter.isEmpty() || draftEmpty ? "Закрыть" : "Стереть";
        } else if (screen == LIST) {
            left = "Меню";
            center = convAt(sel) == null ? (newRow() ? "Создать" : "") : "Открыть";
            right = query.isEmpty() ? "Выход" : "Стереть";
        } else if (screen == THREAD) {
            left = "Меню"; center = tsel >= msgs.size() ? "Написать" : "Действия"; right = "Назад";
        } else {
            left = "Контакты";
            center = suggSel >= 0 || !typed.isEmpty() ? "Добавить" : recips.isEmpty() ? "" : "Текст";
            right = typed.isEmpty() ? (recips.isEmpty() ? "Назад" : "Убрать") : "Стереть";
        }
        set(medium, 15 * sp, t.onSurface);
        float base = mid(top + softH / 2);
        c.drawText(left, 10 * d, base, text);
        c.drawText(right, w - 10 * d - text.measureText(right), base, text);
        text.setColor(t.primary);
        c.drawText(center, (w - text.measureText(center)) / 2, base, text);
    }

    boolean draftEmpty = true; // поле ввода пустое (правая софт закрывает, а не стирает)

    private void drawSheet(Canvas c, int w, int h, float softH, Sheet s) {
        float rowH = 34 * sp / baseSp * d;
        float titleH = 40 * d * fontScale;
        float bottom = h - softH;
        float maxList = h * 0.82f - softH - titleH;
        int visible = Math.max(1, (int) (maxList / rowH));
        int rows = Math.min(visible, Math.max(1, s.size()));
        if (s.sel < s.top) s.top = s.sel;
        if (s.sel >= s.top + visible) s.top = s.sel - visible + 1;
        float top = bottom - titleH - rows * rowH - 8 * d;
        float rad = 24 * d;
        fill.setColor(t.surfaceContainerHigh);
        r.set(0, top, w, bottom + rad);
        c.drawRoundRect(r, rad, rad, fill);
        set(medium, 17 * sp, t.onSurface);
        float tb = top + titleH / 2 - (text.ascent() + text.descent()) / 2 + 2 * d;
        c.drawText(fit(s.title, w - 70 * d), 20 * d, tb, text);
        if (s.size() > visible) {
            set(regular, 13 * sp, t.onSurfaceVariant);
            String pos = (s.sel + 1) + "/" + s.size();
            c.drawText(pos, w - 20 * d - text.measureText(pos), tb, text);
        }
        float y = top + titleH;
        for (int k = s.top; k < Math.min(s.size(), s.top + visible); k++, y += rowH) {
            boolean sel = k == s.sel;
            if (sel) {
                fill.setColor(t.primaryContainer);
                r.set(8 * d, y + 2 * d, w - 8 * d, y + rowH - 2 * d);
                c.drawRoundRect(r, (rowH - 4 * d) / 2, (rowH - 4 * d) / 2, fill);
            }
            float left = 20 * d, right = w - 20 * d;
            String val = s.value != null ? s.value[k] : null;
            if (val != null) {
                if (sel && s.adjust != null && s.adjust[k]) val = "‹ " + val + " ›";
                set(regular, 15 * sp, sel ? t.onPrimaryContainer : t.onSurfaceVariant);
                float vw = Math.min(text.measureText(val), (right - left) * 0.55f);
                float cy = y + rowH / 2 - (text.ascent() + text.descent()) / 2;
                c.drawText(fit(val, vw + 1), right - vw, cy, text);
                right -= vw + 8 * d;
            }
            set(sel ? medium : regular, 16 * sp, sel ? t.onPrimaryContainer : t.onSurface);
            float cy = y + rowH / 2 - (text.ascent() + text.descent()) / 2;
            c.drawText(fit(s.main[k], right - left), left, cy, text);
        }
    }

    private void drawSnack(Canvas c, int w, int h) {
        set(regular, 14 * sp, t.surface);
        String s = fit(snack, w - 48 * d);
        float tw = text.measureText(s);
        float ch = 14 * sp * 2.2f;
        float bottom = (inputOpen && inputTop > 0 ? inputTop - counterH() : h - softH()) - 8 * d;
        r.set((w - tw) / 2 - 16 * d, bottom - ch, (w + tw) / 2 + 16 * d, bottom);
        fill.setColor(t.onSurface);
        c.drawRoundRect(r, ch / 2, ch / 2, fill);
        c.drawText(s, (w - tw) / 2, mid(r.centerY()), text);
    }
}
