package com.closecircle.api.invitation;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * Emails the invitee a link and a short code. Does nothing unless SMTP is configured (MAIL_HOST and MAIL_FROM),
 * and never throws: the invitation already exists and is visible in the app. The code and the email text are
 * never logged.
 */
@Component
public class InvitationMailer {
    private static final Logger log = LoggerFactory.getLogger(InvitationMailer.class);

    private final ObjectProvider<JavaMailSender> sender;
    private final String from;
    private final String baseUrl;

    public InvitationMailer(ObjectProvider<JavaMailSender> sender,
            @Value("${closecircle.mail.from:}") String from,
            @Value("${closecircle.mail.public-base-url:}") String baseUrl) {
        this.sender = sender;
        this.from = from;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    @Async
    public void send(String to, String inviterName, String groupName, String displayCode, Instant expiresAt) {
        JavaMailSender mail = sender.getIfAvailable();
        if (mail == null || from.isBlank()) {
            return;
        }
        var message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(inviterName + " te invită în grupul " + groupName + " pe CloseCircle");
        message.setText(body(inviterName, groupName, displayCode, expiresAt));
        try {
            mail.send(message);
        } catch (RuntimeException e) {
            log.warn("Invitation email was not sent ({})", e.getClass().getSimpleName());
        }
    }

    String body(String inviterName, String groupName, String displayCode, Instant expiresAt) {
        String deadline = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss").withZone(ZoneOffset.UTC).format(expiresAt);
        return inviterName + " te-a invitat în grupul \"" + groupName + "\" pe CloseCircle.\n\n"
                + "Deschide invitația în aplicație:\n" + baseUrl + "/invite?code=" + displayCode + "\n\n"
                + "Sau introdu codul în aplicație (Alerte > Am un cod): " + displayCode + "\n\n"
                + "Folosește aceeași adresă de email cu care ești înregistrat în CloseCircle. "
                + "Invitația expiră la " + deadline + " UTC.\n";
    }
}
