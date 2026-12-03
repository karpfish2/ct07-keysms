package io.github.keysms;

import android.app.IntentService;
import android.content.Intent;
import android.telephony.SubscriptionInfo;
import android.telephony.TelephonyManager;

import java.util.List;

/** Быстрый ответ SMS, когда входящий звонок отклоняют с сообщением. */
public final class RespondService extends IntentService {
    public RespondService() {
        super("respond");
    }

    @Override
    protected void onHandleIntent(Intent i) {
        if (i == null || !TelephonyManager.ACTION_RESPOND_VIA_MESSAGE.equals(i.getAction())) return;
        String text = i.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null || text.trim().isEmpty()) return;
        List<String> addrs = Sender.addressesOf(i.getData());
        if (addrs.isEmpty()) return;
        Prefs p = new Prefs(this);
        int sub = i.getIntExtra("subscription", -1);
        if (sub < 0) {
            List<SubscriptionInfo> subs = Sender.subs(this);
            if (subs.size() == 1) sub = subs.get(0).getSubscriptionId();
            else if (p.sim > 0 && p.sim <= subs.size()) sub = subs.get(p.sim - 1).getSubscriptionId();
        }
        Sender.send(this, addrs, text.trim(), sub, p.delivery, -1);
    }
}
