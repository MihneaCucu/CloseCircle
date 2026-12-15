package com.closecircle.api.push;

import java.util.Map;
import java.util.UUID;

import com.google.firebase.messaging.AndroidConfig;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/** Sends a push to every registered device of the given users. Best effort: the app still polls as a fallback. */
@Component
public class PushSender {
    private static final Logger log = LoggerFactory.getLogger(PushSender.class);

    private final JdbcTemplate jdbc;
    private final ObjectProvider<FirebaseMessaging> fcm;

    public PushSender(JdbcTemplate jdbc, ObjectProvider<FirebaseMessaging> fcm) {
        this.jdbc = jdbc;
        this.fcm = fcm;
    }

    /**
     * @param notificationIds recipient user to the id of the stored notification they got. The id travels in the
     *                        push so the app shows the same notification once, whether the poll or the push is first.
     */
    @Async
    public void send(Map<UUID, UUID> notificationIds, String title, long eventAtMillis) {
        FirebaseMessaging messaging = fcm.getIfAvailable();
        if (messaging == null || notificationIds.isEmpty()) {
            return;
        }
        var rows = jdbc.queryForList("SELECT fcm_token, user_id FROM device_tokens WHERE user_id = ANY (?)",
                (Object) notificationIds.keySet().toArray(UUID[]::new));
        for (var row : rows) {
            String token = (String) row.get("fcm_token");
            UUID notificationId = notificationIds.get((UUID) row.get("user_id"));
            try {
                // Data-only, high priority: the app's service builds the notification, so it matches the polled one.
                messaging.send(Message.builder().setToken(token)
                        .setAndroidConfig(AndroidConfig.builder().setPriority(AndroidConfig.Priority.HIGH).build())
                        .putData("notificationId", notificationId.toString())
                        .putData("title", title)
                        .putData("eventAt", Long.toString(eventAtMillis))
                        .build());
            } catch (FirebaseMessagingException e) {
                if (e.getMessagingErrorCode() == MessagingErrorCode.UNREGISTERED) {
                    jdbc.update("DELETE FROM device_tokens WHERE fcm_token = ?", token);
                } else {
                    log.warn("Push failed ({})", e.getMessagingErrorCode());
                }
            } catch (RuntimeException e) {
                log.warn("Push failed ({})", e.getClass().getSimpleName());
            }
        }
    }
}
