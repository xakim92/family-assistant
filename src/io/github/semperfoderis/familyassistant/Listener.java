package io.github.semperfoderis.familyassistant;

import android.app.Notification;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Reads notifications of the apps the user picked. Everything else is dropped before its text is read.
 * Nothing here writes to the system log.
 */
public class Listener extends NotificationListenerService {
    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            String pkg = sbn.getPackageName();
            if (pkg.equals(getPackageName())) return;
            Core core = Vault.core(this);
            if (!core.listens(pkg)) return;
            Notification n = sbn.getNotification();
            if ((n.flags & (Notification.FLAG_GROUP_SUMMARY | Notification.FLAG_ONGOING_EVENT)) != 0) return;
            Bundle x = n.extras;
            String title = text(x.getCharSequence(Notification.EXTRA_TITLE));
            Parcelable[] messages = x.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (messages != null && messages.length > 0) {
                String chat = text(x.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
                boolean group = x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION);
                // The notification repeats earlier messages; Core recognises repeats and ignores them.
                for (Parcelable p : messages) {
                    if (!(p instanceof Bundle)) continue;
                    Bundle m = (Bundle) p;
                    CharSequence who = m.getCharSequence("sender");
                    if (who == null && m.getParcelable("sender_person") != null)
                        who = ((android.app.Person) m.getParcelable("sender_person")).getName();
                    if (who == null) continue; // the user's own reply
                    String sender = group ? (chat.isEmpty() ? title : chat) + ": " + who : who.toString();
                    core.receive(pkg, sender, text(m.getCharSequence("text")), m.getLong("time", n.when));
                }
                return;
            }
            String body = text(x.getCharSequence(Notification.EXTRA_BIG_TEXT));
            if (body.isEmpty()) body = text(x.getCharSequence(Notification.EXTRA_TEXT));
            // Mail apps put the subject in the text and the start of the letter in the big text.
            String head = text(x.getCharSequence(Notification.EXTRA_TEXT));
            if (!head.isEmpty() && !body.startsWith(head)) body = head + ". " + body;
            core.receive(pkg, title, body, n.when);
        } catch (Exception ignored) {
            // Never log: the message could end up in the log.
        }
    }

    /** Android does not send old notifications again after the service was stopped, so read the ones on screen. */
    @Override
    public void onListenerConnected() {
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) for (StatusBarNotification sbn : active) onNotificationPosted(sbn);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onListenerDisconnected() {
        requestRebind(new android.content.ComponentName(this, Listener.class));
    }

    private static String text(CharSequence c) {
        return c == null ? "" : c.toString();
    }
}
