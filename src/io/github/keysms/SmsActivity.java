package io.github.keysms;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.Telephony;
import android.telephony.SmsMessage;
import android.telephony.SubscriptionInfo;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/**
 * «Сообщения» для кнопочного CT07.
 * Беседы: ↑/↓, * # страница, OK открыть, зелёная — позвонить, цифры — поиск T9, долгое OK — действия.
 * Беседа: ↑/↓ по сообщениям, OK на поле ответа — набор (T9-клавиатура), OK — отправить; на сообщении — действия.
 * Новое: цифры — имя (T9) или номер, ↑/↓ подсказки, OK — добавить получателя, затем OK — к тексту.
 */
public final class SmsActivity extends Activity {
    private static final int SHEET_MENU = 1, SHEET_CONV = 2, SHEET_THREAD = 3, SHEET_MSG = 4, SHEET_CONFIRM = 5,
            SHEET_SIM = 6, SHEET_INFO = 7;
    private static final int M_NEW = 0, M_SIM = 1, M_DELIVERY = 2, M_SOUND = 3, M_VIBRATE = 4, M_COLOR = 5,
            M_THEME = 6, M_FONT = 7, M_DEFAULT = 8, M_EXIT = 9;
    private static final int A_OPEN = 20, A_CALL = 21, A_READ = 22, A_CONTACT = 23, A_SAVE = 24, A_DEL_THREAD = 25,
            A_COPY = 26, A_FORWARD = 27, A_RESEND = 28, A_DEL_MSG = 29, A_INFO = 30, A_YES = 31, A_NO = 32;
    private static final int REQ_PERM = 1, REQ_PICK = 2;
    private static final int MSG_LIMIT = 400;
    static final String CONTACTS_PKG = "io.github.keycontacts";

    /** Беседа, открытая на экране (её сообщения не попадают в уведомление). */
    static volatile long visibleThread = -1;

    private SmsView view;
    private FrameLayout root;
    private Prefs prefs;
    private HandlerThread worker;
    private Handler wh;
    private final Handler h = new Handler();
    private boolean resumed, asked;

    private List<Store.Num> nums = Collections.emptyList();
    private HashMap<String, Store.Num> idx = new HashMap<>();
    private List<Store.Conv> all = Collections.emptyList();
    private List<SubscriptionInfo> subs = Collections.emptyList();

    // беседа
    private long threadId = -1;
    private List<String> addrs = new ArrayList<>();
    private String draftKey;
    private int gen;

    // новое сообщение
    private final List<String> recAddrs = new ArrayList<>();

    // ввод
    private EditText edit;
    private int inputDown = -1;
    private boolean inputCancel;

    // клавиши
    private int downCode = -1;
    private boolean okDown, backLong;

    // панели
    private Store.Conv sheetConv;
    private Store.Msg sheetMsg;
    private int confirmAction;
    private String pendingText;
    private Store.Msg pendingResend;

    private final ContentObserver mouseObserver = new ContentObserver(new Handler()) {
        @Override
        public void onChange(boolean self) {
            MouseMode.removeSelf(SmsActivity.this);
        }
    };

    private final Runnable reloadRun = new Runnable() {
        @Override
        public void run() {
            reload();
        }
    };

    private final ContentObserver dataObserver = new ContentObserver(new Handler()) {
        @Override
        public void onChange(boolean self) {
            h.removeCallbacks(reloadRun);
            h.postDelayed(reloadRun, 300);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        prefs = new Prefs(this);
        view = new SmsView(this);
        view.setFocusable(false); // все клавиши приходят в onKeyDown активити
        view.setFontScale(Prefs.FONT[prefs.font]);
        root = new FrameLayout(this);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        root.addView(view);
        setContentView(root);
        worker = new HandlerThread("sms-io");
        worker.start();
        wh = new Handler(worker.getLooper());
        applyTheme();
        view.noAccess = !hasAccess();
        handleIntent(getIntent());
    }

    @Override
    protected void onDestroy() {
        worker.quit();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handleIntent(i);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        MouseMode.removeSelf(this);
        ContentResolver cr = getContentResolver();
        cr.registerContentObserver(MouseMode.URI, false, mouseObserver);
        view.noAccess = !hasAccess();
        view.notDefault = !Sender.isDefault(this);
        if (view.noAccess) {
            if (!asked) { asked = true; askAccess(); }
        } else {
            cr.registerContentObserver(Store.ALL, true, dataObserver);
            cr.registerContentObserver(Store.SMS, true, dataObserver);
            cr.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, dataObserver);
            reload();
        }
        updateVisible();
        Notifier.cancel(this, Notifier.ID_FAIL);
        Notifier.cancel(this, Notifier.ID_MMS);
        view.invalidate();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        getContentResolver().unregisterContentObserver(mouseObserver);
        getContentResolver().unregisterContentObserver(dataObserver);
        h.removeCallbacks(reloadRun);
        if (edit != null) saveDraft(edit.getText().toString());
        updateVisible();
    }

    private void updateVisible() {
        visibleThread = resumed && view.screen == SmsView.THREAD ? threadId : -1;
    }

    // ---------------- доступ ----------------

    private boolean hasAccess() {
        return checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    private void askAccess() {
        requestPermissions(new String[]{Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS,
                Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_CONTACTS,
                Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE}, REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        view.noAccess = !hasAccess();
        if (!view.noAccess) reload();
        view.invalidate();
    }

    // ---------------- интенты ----------------

    private void handleIntent(Intent i) {
        if (i == null) return;
        String a = i.getAction();
        Uri data = i.getData();
        if (edit != null) closeInput(true);
        view.sheet = null;
        long tid = i.getLongExtra(Notifier.EXTRA_THREAD, -1);
        String addr = i.getStringExtra(Notifier.EXTRA_ADDR);
        if (tid > 0) {
            List<String> l = new ArrayList<>();
            if (addr != null) l.add(addr);
            openThreadId(tid, l);
        } else if (data != null && ("sms".equals(data.getScheme()) || "smsto".equals(data.getScheme()))) {
            List<String> l = Sender.addressesOf(data);
            String text = i.getStringExtra("sms_body");
            if (text == null) text = i.getStringExtra(Intent.EXTRA_TEXT);
            if (text == null) text = Sender.bodyOf(data);
            if (l.isEmpty()) openNew(text);
            else openFor(l, text);
        } else if (Intent.ACTION_SEND.equals(a)) {
            openNew(i.getStringExtra(Intent.EXTRA_TEXT));
        } else if (Intent.ACTION_VIEW.equals(a) && i.getStringExtra("address") != null) {
            List<String> l = new ArrayList<>();
            for (String s : i.getStringExtra("address").split("[,;]")) if (!s.trim().isEmpty()) l.add(s.trim());
            openFor(l, i.getStringExtra("sms_body"));
        } else if (addr != null) { // уведомление «не отправлено»
            List<String> l = new ArrayList<>();
            l.add(addr);
            openFor(l, null);
        } else if (view.screen == SmsView.NEW && recAddrs.isEmpty() && view.typed.isEmpty()) {
            showList();
        }
        updateVisible();
        view.invalidate();
    }

    private void showList() {
        view.screen = SmsView.LIST;
        threadId = -1;
        view.msgs = Collections.emptyList();
        view.resetScroll();
        updateVisible();
    }

    // ---------------- данные ----------------

    private void applyTheme() {
        ThemeColors t = prefs.theme();
        view.t = t;
        Window w = getWindow();
        w.setStatusBarColor(t.surface);
        w.setNavigationBarColor(t.surface);
        w.getDecorView().setSystemUiVisibility(prefs.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        if (edit != null) styleEdit(edit);
        view.invalidate();
    }

    private void reload() {
        if (view.noAccess) return;
        final int g = ++gen;
        final long tid = threadId;
        final List<String> ad = new ArrayList<>(addrs);
        final boolean inThread = view.screen == SmsView.THREAD;
        final boolean mark = resumed && inThread;
        wh.post(new Runnable() {
            @Override
            public void run() {
                final ContentResolver cr = getContentResolver();
                final List<Store.Num> n = Store.loadNumbers(cr);
                final HashMap<String, Store.Num> ix = Store.index(n);
                final List<Store.Conv> cv = Store.loadConvs(cr, ix);
                final List<SubscriptionInfo> sb = Sender.subs(SmsActivity.this);
                long t = tid;
                if (inThread && t <= 0 && !ad.isEmpty()) {
                    String key = Store.convKey(ad);
                    for (Store.Conv v : cv) if (v.key.equals(key)) { t = v.id; break; }
                }
                final long ft = t;
                final List<Store.Msg> ms = inThread ? Store.loadMsgs(cr, t, MSG_LIMIT) : null;
                if (mark && t > 0 && Store.markRead(cr, t)) Notifier.update(SmsActivity.this, false);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (g != gen) return; // пока грузили, началась новая загрузка
                        nums = n;
                        idx = ix;
                        all = cv;
                        subs = sb;
                        view.loaded = true;
                        view.sims = simLabels();
                        applyList();
                        if (view.screen == SmsView.THREAD && ms != null && tid == threadId) {
                            if (threadId <= 0 && ft > 0) threadId = ft;
                            for (Store.Conv v : all) {
                                if (v.id == threadId) {
                                    if (!v.addrs.isEmpty()) addrs = new ArrayList<>(v.addrs);
                                    break;
                                }
                            }
                            view.title = Store.names(idx, addrs);
                            boolean keep = view.tsel < view.msgs.size();
                            view.setMsgs(ms, keep);
                            updateVisible();
                        }
                        if (view.screen == SmsView.NEW) newChanged();
                        view.invalidate();
                    }
                });
            }
        });
    }

    private HashMap<Integer, String> simLabels() {
        if (subs.size() < 2) return null;
        HashMap<Integer, String> m = new HashMap<>();
        for (SubscriptionInfo s : subs) m.put(s.getSubscriptionId(), "SIM" + (s.getSimSlotIndex() + 1));
        return m;
    }

    /** Фильтр T9 и черновики; выделение остаётся на той же беседе. */
    private void applyList() {
        Store.Conv was = view.convAt(view.sel);
        boolean wasNew = view.newRow() && view.sel == 0;
        String q = view.query;
        List<Store.Conv> out = new ArrayList<>();
        for (Store.Conv v : all) {
            v.draft = prefs.draft(v.key);
            if (q.isEmpty() || T9.match(v.t9, v.digits, q) > 0) out.add(v);
        }
        view.shown = out;
        if (wasNew) { view.sel = 0; return; }
        if (was != null) {
            for (int k = 0; k < out.size(); k++) {
                if (out.get(k).id == was.id) { view.sel = k + (view.newRow() ? 1 : 0); return; }
            }
        }
        if (view.sel >= view.listCount()) view.sel = Math.max(0, view.listCount() - 1);
    }

    // ---------------- беседа ----------------

    private void openThread(Store.Conv v) {
        openThreadId(v.id, v.addrs);
    }

    private void openThreadId(long id, List<String> a) {
        threadId = id;
        addrs = new ArrayList<>(a);
        for (Store.Conv v : all) if (v.id == id && !v.addrs.isEmpty()) { addrs = new ArrayList<>(v.addrs); break; }
        enterThread();
    }

    /** Беседа с этими получателями (существующая или новая); text — в поле ввода. */
    private void openFor(List<String> a, String text) {
        threadId = -1;
        addrs = new ArrayList<>(a);
        String key = Store.convKey(addrs);
        for (Store.Conv v : all) if (v.key.equals(key)) { threadId = v.id; break; }
        enterThread();
        if (text != null && !text.isEmpty()) {
            String d = view.draft == null ? "" : view.draft;
            view.draft = d.isEmpty() ? text : d + " " + text;
            openInput();
        }
    }

    private void enterThread() {
        view.screen = SmsView.THREAD;
        view.title = Store.names(idx, addrs);
        view.msgs = Collections.emptyList();
        view.tsel = 0;
        view.resetScroll();
        draftKey = Store.convKey(addrs);
        String d = prefs.draft(draftKey);
        view.draft = d == null ? "" : d;
        updateVisible();
        reload();
    }

    private void saveDraft(String text) {
        view.draft = text == null ? "" : text;
        prefs.draft(draftKey, text);
    }

    // ---------------- новое сообщение ----------------

    private void openNew(String text) {
        recAddrs.clear();
        view.recips = "";
        view.typed = "";
        view.fwd = text != null && !text.isEmpty() ? text : null;
        view.suggSel = -1;
        view.screen = SmsView.NEW;
        view.resetScroll();
        threadId = -1;
        updateVisible();
        newChanged();
    }

    private void newChanged() {
        String q = view.typed;
        List<Store.Num> out = new ArrayList<>();
        if (q.isEmpty()) {
            out.addAll(nums);
        } else {
            final HashMap<Store.Num, Integer> score = new HashMap<>();
            for (Store.Num n : nums) {
                int s = T9.match(n.key, n.digits, q);
                if (s > 0) { out.add(n); score.put(n, s); }
            }
            Collections.sort(out, new Comparator<Store.Num>() {
                @Override
                public int compare(Store.Num a, Store.Num b) {
                    return score.get(b) - score.get(a);
                }
            });
        }
        if (out.size() > 200) out = new ArrayList<>(out.subList(0, 200));
        view.sugg = out;
        if (view.suggSel >= out.size()) view.suggSel = -1;
        StringBuilder sb = new StringBuilder();
        for (String a : recAddrs) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(Store.name(idx, a));
        }
        view.recips = sb.toString();
    }

    private void addRecipient(String number) {
        if (number == null || number.trim().isEmpty()) return;
        String key = Store.key(number);
        for (String a : recAddrs) if (Store.key(a).equals(key)) { view.showSnack("Уже добавлен"); return; }
        recAddrs.add(number.trim());
        view.typed = "";
        view.suggSel = -1;
        newChanged();
    }

    /** Получатели выбраны — к беседе с ними и к тексту. */
    private void newDone() {
        if (recAddrs.isEmpty()) return;
        String text = view.fwd;
        openFor(new ArrayList<>(recAddrs), null);
        if (text != null) view.draft = view.draft == null || view.draft.isEmpty() ? text : view.draft + " " + text;
        openInput();
    }

    // ---------------- ввод текста ----------------

    private void styleEdit(EditText e) {
        ThemeColors t = view.t;
        e.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15 * view.sp);
        e.setTextColor(t.onSurface);
        e.setHintTextColor(t.onSurfaceVariant);
        e.setHighlightColor(ThemeColors.withAlpha(t.primary, 0x60));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.surfaceContainerHighest);
        bg.setCornerRadius(12 * view.d);
        bg.setStroke(Math.max(1, Math.round(2 * view.d)), t.primary);
        e.setBackground(bg);
    }

    private void openInput() {
        if (edit != null) return;
        if (view.notDefault) view.showSnack("Не основное приложение SMS — Меню");
        inputDown = -1;
        view.sheet = null;
        edit = new EditText(this);
        // Без MULTI_LINE: T9-клавиатура не вставляет перевод строки на OK, но текст переносится на 4 строки.
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        edit.setHorizontallyScrolling(false);
        edit.setMaxLines(4);
        edit.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        edit.setHint("Сообщение");
        styleEdit(edit);
        int pad = Math.round(8 * view.d);
        edit.setPadding(pad, pad / 2, pad, pad / 2);
        String init = view.draft == null ? "" : view.draft;
        edit.setText(init);
        edit.setSelection(init.length());
        edit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView tv, int action, KeyEvent e) {
                if (action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_DONE) {
                    sendInput();
                    return true;
                }
                return false;
            }
        });
        edit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                updateCounter();
                view.invalidate();
            }
        });
        edit.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (view.inputTop != t) {
                    view.inputTop = t;
                    view.invalidate();
                }
            }
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.bottomMargin = Math.round(view.softH() + 4 * view.d);
        lp.leftMargin = lp.rightMargin = Math.round(8 * view.d);
        // У T9-клавиатуры CT07 есть панель внизу: окно сжимается над ней, поле и бар остаются видны
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        root.addView(edit, lp);
        view.inputOpen = true;
        view.inputTop = 0;
        updateCounter();
        edit.requestFocus();
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(edit, 0);
        view.invalidate();
    }

    private void updateCounter() {
        String s = edit == null ? "" : edit.getText().toString();
        view.draftEmpty = s.isEmpty();
        if (s.isEmpty()) { view.counter = ""; return; }
        int[] l = SmsMessage.calculateLength(s, false); // {частей, использовано, осталось, кодировка}
        view.counter = l[2] + (l[0] > 1 ? " · " + l[0] + " SMS" : "");
    }

    private void closeInput(boolean keepDraft) {
        if (edit == null) return;
        if (keepDraft) saveDraft(edit.getText().toString());
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(edit.getWindowToken(), 0);
        // T9-клавиатура CT07 иначе продолжает считать поле активным и перехватывает OK/D-pad
        edit.setInputType(InputType.TYPE_NULL);
        imm.restartInput(edit);
        edit.clearFocus();
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        root.removeView(edit);
        // фокус — на контейнер без текстового ввода, иначе IME остаётся привязан и всплывает от цифр
        root.requestFocus();
        imm.restartInput(root);
        imm.hideSoftInputFromWindow(root.getWindowToken(), 0);
        edit = null;
        view.inputOpen = false;
        view.inputTop = 0;
        view.tsel = view.msgs.size();
        view.invalidate();
    }

    private void sendInput() {
        if (edit == null) return;
        String text = edit.getText().toString().trim();
        if (text.isEmpty()) { view.showSnack("Пустое сообщение"); return; }
        send(text);
    }

    private void backspace() {
        Editable t = edit.getText();
        int s = edit.getSelectionStart(), e = edit.getSelectionEnd();
        if (s < 0) s = e = t.length();
        if (s != e) t.delete(Math.min(s, e), Math.max(s, e));
        else if (s > 0) t.delete(s - 1, s);
    }

    /** Ввод: T9-клавиатура получает клавиши раньше нас; сюда доходит то, что она не взяла. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (edit == null) return super.dispatchKeyEvent(e);
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (down && e.getRepeatCount() == 0) inputDown = code;
                else if (!down && inputDown == code) { inputDown = -1; sendInput(); } // нажатие началось уже в поле
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                if (down && e.getRepeatCount() == 0) inputDown = code;
                else if (!down && inputDown == code) { inputDown = -1; closeInput(true); }
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        inputDown = code;
                        inputCancel = edit.length() == 0;
                    }
                    if (!inputCancel) backspace();
                } else if (inputDown == code) {
                    inputDown = -1;
                    if (inputCancel) closeInput(true);
                }
                return true;
            case KeyEvent.KEYCODE_CALL:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // ---------------- отправка ----------------

    private void send(String text) {
        if (addrs.isEmpty()) { view.showSnack("Нет получателя"); return; }
        if (subs.isEmpty()) subs = Sender.subs(this);
        if (subs.isEmpty()) { view.showSnack("Нет SIM-карты"); return; }
        if (subs.size() > 1 && (prefs.sim <= 0 || prefs.sim > subs.size())) {
            pendingText = text;
            pendingResend = null;
            simSheet();
            return;
        }
        doSend(text, chosenSub());
    }

    private int chosenSub() {
        if (subs.size() == 1) return subs.get(0).getSubscriptionId();
        if (prefs.sim > 0 && prefs.sim <= subs.size()) return subs.get(prefs.sim - 1).getSubscriptionId();
        return -1;
    }

    private void doSend(final String text, final int sub) {
        if (edit != null) {
            edit.setText("");
            closeInput(false);
        }
        saveDraft(null);
        final List<String> to = new ArrayList<>(addrs);
        final long tid = threadId;
        final boolean report = prefs.delivery;
        wh.post(new Runnable() {
            @Override
            public void run() {
                final long t = Sender.send(SmsActivity.this, to, text, sub, report, tid);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (threadId <= 0 && t > 0 && view.screen == SmsView.THREAD) threadId = t;
                        if (view.notDefault) view.showSnack("Отправлено (не основное приложение)");
                        view.tsel = view.msgs.size() + 1; // к полю ответа после перезагрузки
                        updateVisible();
                        reload();
                    }
                });
            }
        });
    }

    private void resend(final Store.Msg m) {
        if (subs.isEmpty()) subs = Sender.subs(this);
        if (subs.isEmpty()) { view.showSnack("Нет SIM-карты"); return; }
        int sub = -1;
        for (SubscriptionInfo s : subs) if (s.getSubscriptionId() == m.sub) sub = m.sub;
        if (sub < 0) {
            if (subs.size() > 1 && (prefs.sim <= 0 || prefs.sim > subs.size())) {
                pendingText = null;
                pendingResend = m;
                simSheet();
                return;
            }
            sub = chosenSub();
        }
        doResend(m, sub);
    }

    private void doResend(final Store.Msg m, final int sub) {
        final boolean report = prefs.delivery;
        wh.post(new Runnable() {
            @Override
            public void run() {
                Sender.resend(SmsActivity.this, m, sub, report);
            }
        });
    }

    // ---------------- действия ----------------

    private void start(Intent i) {
        try {
            startActivity(i);
        } catch (ActivityNotFoundException | SecurityException e) {
            view.showSnack("Нет подходящего приложения");
        }
    }

    private void call(String number) {
        if (number == null || number.isEmpty()) return;
        Uri u = Uri.fromParts("tel", number, null);
        try {
            startActivity(new Intent(Intent.ACTION_CALL, u));
        } catch (Exception e) {
            start(new Intent(Intent.ACTION_DIAL, u));
        }
    }

    private void openContactOrSave(String number) {
        Store.Num n = idx.get(Store.key(number));
        boolean own = getPackageManager().getLaunchIntentForPackage(CONTACTS_PKG) != null;
        Intent i;
        if (n != null) {
            i = new Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, n.contactId));
        } else {
            i = new Intent(Intent.ACTION_INSERT_OR_EDIT);
            i.setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE);
            i.putExtra(ContactsContract.Intents.Insert.PHONE, number);
        }
        if (own) i.setPackage(CONTACTS_PKG);
        start(i);
    }

    private void pickContact() {
        Intent i = new Intent(Intent.ACTION_PICK, Phone.CONTENT_URI);
        if (getPackageManager().getLaunchIntentForPackage(CONTACTS_PKG) != null) i.setPackage(CONTACTS_PKG);
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (ActivityNotFoundException e) {
            view.showSnack("Нет приложения контактов");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        Cursor c = null;
        try {
            c = getContentResolver().query(data.getData(), new String[]{Phone.NUMBER}, null, null, null);
            if (c != null && c.moveToFirst()) {
                if (view.screen != SmsView.NEW) openNew(null);
                addRecipient(c.getString(0));
            }
        } catch (Exception e) {
            view.showSnack("Не удалось прочитать номер");
        } finally {
            if (c != null) c.close();
        }
        view.invalidate();
    }

    private void deleteThread(final long id) {
        if (id <= 0) { showList(); return; }
        final ContentResolver cr = getContentResolver();
        final String key = sheetConv != null && sheetConv.id == id ? sheetConv.key : draftKey;
        wh.post(new Runnable() {
            @Override
            public void run() {
                final boolean ok = Store.deleteThread(cr, id);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        view.showSnack(ok ? "Беседа удалена" : "Не удалось удалить");
                        if (ok) prefs.draft(key, null);
                        if (view.screen == SmsView.THREAD && threadId == id) showList();
                        reload();
                    }
                });
            }
        });
    }

    private void deleteMsg(final Store.Msg m) {
        final ContentResolver cr = getContentResolver();
        wh.post(new Runnable() {
            @Override
            public void run() {
                final boolean ok = Store.deleteMsg(cr, m.id);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        view.showSnack(ok ? "Удалено" : "Не удалось удалить");
                        reload();
                    }
                });
            }
        });
    }

    private void markRead(final long id) {
        final ContentResolver cr = getContentResolver();
        wh.post(new Runnable() {
            @Override
            public void run() {
                if (Store.markRead(cr, id)) Notifier.update(SmsActivity.this, false);
            }
        });
    }

    // ---------------- клавиши ----------------

    private static boolean isDigit(int code) {
        return code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9;
    }

    private static boolean passThrough(int code) {
        return code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_POWER || code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_ENDCALL;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (passThrough(code)) return super.onKeyDown(code, e);
        boolean first = e.getRepeatCount() == 0;
        if (first) { downCode = code; okDown = false; backLong = false; }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            if (first) {
                if (view.sheet != null) { selectSheet(view.sheet); view.invalidate(); }
                else { okDown = true; e.startTracking(); }
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_SOFT_RIGHT) {
            if (e.getRepeatCount() == 3 && view.sheet == null) {
                if (view.screen == SmsView.LIST && !view.query.isEmpty()) { view.query = ""; applyList(); backLong = true; }
                else if (view.screen == SmsView.NEW && !view.typed.isEmpty()) { view.typed = ""; newChanged(); backLong = true; }
                view.invalidate();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SOFT_LEFT) return true;
        if (view.sheet != null) sheetKeyDown(code, e);
        else if (!view.noAccess) {
            switch (view.screen) {
                case SmsView.LIST: listKeyDown(code, e); break;
                case SmsView.THREAD: threadKeyDown(code, first); break;
                default: newKeyDown(code, e);
            }
        }
        view.invalidate();
        return true;
    }

    @Override
    public boolean onKeyLongPress(int code, KeyEvent e) {
        if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && okDown) {
            okDown = false;
            if (view.sheet == null && !view.noAccess) {
                if (view.screen == SmsView.LIST) {
                    Store.Conv v = view.convAt(view.sel);
                    if (v != null) convSheet(v);
                } else if (view.screen == SmsView.THREAD) {
                    if (view.tsel < view.msgs.size()) msgSheet(view.msgs.get(view.tsel));
                    else threadMenu();
                }
            }
            updateVisible();
            view.invalidate();
            return true;
        }
        if (code == KeyEvent.KEYCODE_0 && view.screen == SmsView.NEW && view.sheet == null && view.typed.endsWith("0")) {
            view.typed = view.typed.substring(0, view.typed.length() - 1) + "+";
            newChanged();
            view.invalidate();
            return true;
        }
        return super.onKeyLongPress(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (passThrough(code)) return super.onKeyUp(code, e);
        boolean mine = code == downCode;
        if (mine) downCode = -1;
        boolean longPress = e.isCanceled() || (e.getFlags() & KeyEvent.FLAG_CANCELED_LONG_PRESS) != 0;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (mine && !longPress && !backLong) back();
                backLong = false;
                break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                if (mine) left();
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (mine && okDown && !longPress) ok();
                okDown = false;
                break;
        }
        updateVisible();
        view.invalidate();
        return true; // MENU/CALL не отдаём PhoneWindow
    }

    private void left() {
        if (view.sheet != null) { view.sheet = null; return; }
        if (view.noAccess) return;
        switch (view.screen) {
            case SmsView.LIST: openMenu(-1); break;
            case SmsView.THREAD: threadMenu(); break;
            default: pickContact();
        }
    }

    private void back() {
        if (view.sheet != null) { view.sheet = null; return; }
        if (view.noAccess) { finish(); return; }
        switch (view.screen) {
            case SmsView.LIST:
                if (!view.query.isEmpty()) {
                    view.query = view.query.substring(0, view.query.length() - 1);
                    view.sel = 0;
                    applyList();
                } else finish();
                break;
            case SmsView.THREAD:
                showList();
                reload();
                break;
            default:
                if (!view.typed.isEmpty()) {
                    view.typed = view.typed.substring(0, view.typed.length() - 1);
                    newChanged();
                } else if (!recAddrs.isEmpty()) {
                    recAddrs.remove(recAddrs.size() - 1);
                    newChanged();
                } else showList();
        }
    }

    private void ok() {
        if (view.noAccess) { askAccess(); return; }
        switch (view.screen) {
            case SmsView.LIST: {
                Store.Conv v = view.convAt(view.sel);
                if (v != null) openThread(v);
                else if (view.newRow()) openNew(null);
                break;
            }
            case SmsView.THREAD:
                if (view.tsel < view.msgs.size()) msgSheet(view.msgs.get(view.tsel));
                else openInput();
                break;
            default:
                if (view.suggSel >= 0 && view.suggSel < view.sugg.size()) addRecipient(view.sugg.get(view.suggSel).number);
                else if (!view.typed.isEmpty()) addRecipient(view.typed);
                else newDone();
        }
    }

    private void listKeyDown(int code, KeyEvent e) {
        int n = view.listCount();
        boolean first = e.getRepeatCount() == 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (n > 0) view.sel = first ? (view.sel + n - 1) % n : Math.max(0, view.sel - 1);
                return;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) view.sel = first ? (view.sel + 1) % n : Math.min(n - 1, view.sel + 1);
                return;
            case KeyEvent.KEYCODE_STAR:
                view.sel = Math.max(0, view.sel - view.pageRows());
                return;
            case KeyEvent.KEYCODE_POUND:
                view.sel = Math.min(Math.max(0, n - 1), view.sel + view.pageRows());
                return;
            case KeyEvent.KEYCODE_CALL: {
                if (!first) return;
                Store.Conv v = view.convAt(view.sel);
                if (v != null && v.addrs.size() == 1) call(v.addrs.get(0));
                return;
            }
        }
        if (first && isDigit(code) && view.query.length() < 20) {
            view.query += (char) ('0' + code - KeyEvent.KEYCODE_0);
            view.sel = 0;
            applyList();
        }
    }

    private void threadKeyDown(int code, boolean first) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: view.threadMove(-1); return;
            case KeyEvent.KEYCODE_DPAD_DOWN: view.threadMove(1); return;
            case KeyEvent.KEYCODE_STAR: if (first) view.threadEdge(false); return;
            case KeyEvent.KEYCODE_POUND: if (first) view.threadEdge(true); return;
            case KeyEvent.KEYCODE_CALL:
                if (first && addrs.size() == 1) call(addrs.get(0));
        }
    }

    private void newKeyDown(int code, KeyEvent e) {
        boolean first = e.getRepeatCount() == 0;
        int n = view.sugg.size();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (n > 0) view.suggSel = view.suggSel <= -1 ? n - 1 : view.suggSel - 1;
                return;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) view.suggSel = view.suggSel >= n - 1 ? -1 : view.suggSel + 1;
                return;
            case KeyEvent.KEYCODE_CALL:
                if (first) newDone();
                return;
        }
        if (!first) return;
        if ((isDigit(code) || code == KeyEvent.KEYCODE_STAR || code == KeyEvent.KEYCODE_POUND) && view.typed.length() < 40) {
            char ch = code == KeyEvent.KEYCODE_STAR ? '*' : code == KeyEvent.KEYCODE_POUND ? '#'
                    : (char) ('0' + code - KeyEvent.KEYCODE_0);
            view.typed += ch;
            view.suggSel = -1;
            newChanged();
            e.startTracking(); // долгое 0 — «+»
        }
    }

    // ---------------- панели ----------------

    private SmsView.Sheet sheet(int kind, String title, List<Integer> ids, List<String> names) {
        SmsView.Sheet s = new SmsView.Sheet();
        s.kind = kind;
        s.title = title;
        s.ids = new int[ids.size()];
        for (int k = 0; k < s.ids.length; k++) s.ids[k] = ids.get(k);
        s.main = names.toArray(new String[0]);
        return s;
    }

    private void convSheet(Store.Conv v) {
        sheetConv = v;
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(A_OPEN); names.add("Открыть");
        if (v.addrs.size() == 1) {
            ids.add(A_CALL); names.add("Позвонить");
            boolean known = idx.containsKey(Store.key(v.addrs.get(0)));
            ids.add(known ? A_CONTACT : A_SAVE); names.add(known ? "Открыть контакт" : "Сохранить в контакты");
        }
        if (v.unread > 0) { ids.add(A_READ); names.add("Отметить прочитанным"); }
        ids.add(A_DEL_THREAD); names.add("Удалить беседу");
        view.sheet = sheet(SHEET_CONV, v.name, ids, names);
    }

    private void threadMenu() {
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(A_OPEN); names.add("Написать");
        if (addrs.size() == 1) {
            ids.add(A_CALL); names.add("Позвонить");
            boolean known = idx.containsKey(Store.key(addrs.get(0)));
            ids.add(known ? A_CONTACT : A_SAVE); names.add(known ? "Открыть контакт" : "Сохранить в контакты");
        }
        if (threadId > 0) { ids.add(A_DEL_THREAD); names.add("Удалить беседу"); }
        sheetConv = null;
        view.sheet = sheet(SHEET_THREAD, view.title, ids, names);
    }

    private void msgSheet(Store.Msg m) {
        sheetMsg = m;
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(A_COPY); names.add("Копировать текст");
        ids.add(A_FORWARD); names.add("Переслать");
        if (m.type == Telephony.Sms.MESSAGE_TYPE_FAILED) { ids.add(A_RESEND); names.add("Отправить ещё раз"); }
        if (!m.out() && addrs.size() > 1) { ids.add(A_CALL); names.add("Позвонить отправителю"); }
        ids.add(A_DEL_MSG); names.add("Удалить");
        ids.add(A_INFO); names.add("Сведения");
        view.sheet = sheet(SHEET_MSG, "Сообщение", ids, names);
    }

    private void confirm(int action, String title, String yes) {
        confirmAction = action;
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(A_YES); names.add(yes);
        ids.add(A_NO); names.add("Отмена");
        view.sheet = sheet(SHEET_CONFIRM, title, ids, names);
    }

    private void simSheet() {
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int k = 0; k < subs.size(); k++) {
            ids.add(k);
            names.add(Sender.simName(subs, subs.get(k).getSubscriptionId()));
        }
        view.sheet = sheet(SHEET_SIM, "Отправить с", ids, names);
    }

    private void infoSheet(Store.Msg m) {
        List<String> lines = new ArrayList<>();
        String who = Store.name(idx, m.address);
        boolean out = m.out();
        lines.add((out ? "Кому: " : "От: ") + who + (who.equals(m.address) ? "" : " (" + m.address + ")"));
        lines.add((out ? "Создано: " : "Получено: ") + Fmt.full(m.date));
        if (!out && m.sent > 0) lines.add("Отправлено: " + Fmt.full(m.sent));
        String sim = Sender.simName(subs, m.sub);
        if (sim != null) lines.add(sim);
        if (out) {
            String st;
            switch (m.type) {
                case Telephony.Sms.MESSAGE_TYPE_OUTBOX:
                case Telephony.Sms.MESSAGE_TYPE_QUEUED: st = "Отправляется"; break;
                case Telephony.Sms.MESSAGE_TYPE_FAILED: st = "Не отправлено" + (m.error != 0 ? " (код " + m.error + ")" : ""); break;
                default:
                    st = m.status == Sender.STATUS_COMPLETE ? "Доставлено" : m.status == Sender.STATUS_FAILED ? "Не доставлено"
                            : m.status == Sender.STATUS_PENDING ? "Отправлено, ждём отчёт" : "Отправлено";
            }
            lines.add("Статус: " + st);
        }
        int[] l = SmsMessage.calculateLength(m.body, false);
        lines.add(m.body.length() + " " + Notifier.plural(m.body.length(), "символ", "символа", "символов")
                + ", " + l[0] + " SMS");
        List<Integer> ids = new ArrayList<>();
        for (int k = 0; k < lines.size(); k++) ids.add(k);
        view.sheet = sheet(SHEET_INFO, "Сведения", ids, lines);
    }

    private void openMenu(int selId) {
        List<Integer> ids = new ArrayList<>();
        ids.add(M_NEW);
        if (subs.size() > 1) ids.add(M_SIM);
        ids.add(M_DELIVERY);
        ids.add(M_SOUND);
        ids.add(M_VIBRATE);
        ids.add(M_COLOR);
        ids.add(M_THEME);
        ids.add(M_FONT);
        if (view.notDefault) ids.add(M_DEFAULT);
        ids.add(M_EXIT);
        SmsView.Sheet s = new SmsView.Sheet();
        s.kind = SHEET_MENU;
        s.title = "Меню";
        int n = ids.size();
        s.ids = new int[n];
        s.main = new String[n];
        s.value = new String[n];
        s.adjust = new boolean[n];
        for (int k = 0; k < n; k++) {
            int id = ids.get(k);
            s.ids[k] = id;
            if (id == selId) s.sel = k;
            switch (id) {
                case M_NEW: s.main[k] = "Новое сообщение"; break;
                case M_SIM:
                    s.main[k] = "Отправлять с";
                    s.value[k] = prefs.sim <= 0 || prefs.sim > subs.size() ? "Спрашивать" : "SIM" + prefs.sim;
                    break;
                case M_DELIVERY: s.main[k] = "Отчёт о доставке"; s.value[k] = prefs.delivery ? "Вкл" : "Выкл"; break;
                case M_SOUND: s.main[k] = "Звук"; s.value[k] = prefs.sound ? "Вкл" : "Выкл"; break;
                case M_VIBRATE: s.main[k] = "Вибрация"; s.value[k] = prefs.vibrate ? "Вкл" : "Выкл"; break;
                case M_COLOR: s.main[k] = "Цвет"; s.value[k] = ThemeColors.SEED_NAMES[prefs.seed]; break;
                case M_THEME: s.main[k] = "Тема"; s.value[k] = prefs.dark ? "Тёмная" : "Светлая"; break;
                case M_FONT: s.main[k] = "Шрифт"; s.value[k] = Math.round(Prefs.FONT[prefs.font] * 100) + " %"; break;
                case M_DEFAULT: s.main[k] = "Сделать основным для SMS"; break;
                case M_EXIT: s.main[k] = "Выход"; break;
            }
            s.adjust[k] = id == M_SIM || id == M_DELIVERY || id == M_SOUND || id == M_VIBRATE || id == M_COLOR
                    || id == M_THEME || id == M_FONT;
        }
        view.sheet = s;
    }

    private void sheetKeyDown(int code, KeyEvent e) {
        SmsView.Sheet s = view.sheet;
        int n = s.size();
        boolean first = e.getRepeatCount() == 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) s.sel = (s.sel + (code == KeyEvent.KEYCODE_DPAD_UP ? n - 1 : 1)) % n;
                return;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (s.kind == SHEET_MENU && first) adjust(s.ids[s.sel], code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return;
        }
        if (!first || !isDigit(code) || s.kind == SHEET_INFO) return;
        if (code != KeyEvent.KEYCODE_0 && code - KeyEvent.KEYCODE_1 < n) {
            s.sel = code - KeyEvent.KEYCODE_1;
            selectSheet(s);
        }
    }

    private void selectSheet(SmsView.Sheet s) {
        if (s.size() == 0) return;
        int id = s.ids[s.sel];
        switch (s.kind) {
            case SHEET_INFO:
                view.sheet = null;
                return;
            case SHEET_SIM: {
                view.sheet = null;
                if (id >= subs.size()) return;
                int sub = subs.get(id).getSubscriptionId();
                if (pendingText != null) doSend(pendingText, sub);
                else if (pendingResend != null) doResend(pendingResend, sub);
                pendingText = null;
                pendingResend = null;
                return;
            }
            case SHEET_CONFIRM:
                view.sheet = null;
                if (id != A_YES) return;
                if (confirmAction == A_DEL_THREAD) deleteThread(sheetConv != null ? sheetConv.id : threadId);
                else if (confirmAction == A_DEL_MSG && sheetMsg != null) deleteMsg(sheetMsg);
                return;
            case SHEET_CONV:
            case SHEET_THREAD: {
                view.sheet = null;
                Store.Conv v = s.kind == SHEET_CONV ? sheetConv : null;
                List<String> a = v != null ? v.addrs : addrs;
                String first = a.isEmpty() ? null : a.get(0);
                switch (id) {
                    case A_OPEN:
                        if (v != null) openThread(v);
                        else openInput();
                        break;
                    case A_CALL: call(first); break;
                    case A_CONTACT:
                    case A_SAVE: if (first != null) openContactOrSave(first); break;
                    case A_READ: if (v != null) markRead(v.id); break;
                    case A_DEL_THREAD:
                        if (v == null) sheetConv = null;
                        confirm(A_DEL_THREAD, "Удалить беседу целиком?", "Удалить");
                        break;
                }
                return;
            }
            case SHEET_MSG: {
                view.sheet = null;
                Store.Msg m = sheetMsg;
                if (m == null) return;
                switch (id) {
                    case A_COPY:
                        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("sms", m.body));
                        view.showSnack("Текст скопирован");
                        break;
                    case A_FORWARD: openNew(m.body); break;
                    case A_RESEND: resend(m); break;
                    case A_CALL: call(m.address); break;
                    case A_DEL_MSG: confirm(A_DEL_MSG, "Удалить сообщение?", "Удалить"); break;
                    case A_INFO: infoSheet(m); break;
                }
                return;
            }
        }
        // главное меню
        switch (id) {
            case M_NEW: view.sheet = null; openNew(null); break;
            case M_DEFAULT: {
                view.sheet = null;
                Intent i = new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT);
                i.putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, getPackageName());
                start(i);
                break;
            }
            case M_EXIT: view.sheet = null; finish(); break;
            default: adjust(id, 1);
        }
    }

    private void adjust(int id, int dir) {
        switch (id) {
            case M_SIM: {
                int n = subs.size() + 1;
                prefs.sim = ((Math.max(0, prefs.sim) + dir) % n + n) % n;
                break;
            }
            case M_DELIVERY: prefs.delivery = !prefs.delivery; break;
            case M_SOUND: prefs.sound = !prefs.sound; break;
            case M_VIBRATE: prefs.vibrate = !prefs.vibrate; break;
            case M_COLOR:
                prefs.seed = (prefs.seed + dir + ThemeColors.SEEDS.length) % ThemeColors.SEEDS.length;
                applyTheme();
                break;
            case M_THEME:
                prefs.dark = !prefs.dark;
                applyTheme();
                break;
            case M_FONT:
                prefs.font = Math.max(0, Math.min(Prefs.FONT.length - 1, prefs.font + dir));
                view.setFontScale(Prefs.FONT[prefs.font]);
                break;
            default:
                return;
        }
        prefs.save();
        openMenu(id);
    }
}
