package com.closecircle.api.push;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;

/** Push is on only when FIREBASE_SERVICE_ACCOUNT_JSON is set; otherwise the bean is null and nothing is sent. */
@Configuration
@EnableAsync
public class PushConfiguration {
    private static final Logger log = LoggerFactory.getLogger(PushConfiguration.class);

    @Bean
    FirebaseMessaging firebaseMessaging(@Value("${closecircle.push.service-account-json:}") String json) {
        if (json.isBlank()) {
            log.info("Push notifications disabled: FIREBASE_SERVICE_ACCOUNT_JSON is not set");
            return null;
        }
        try {
            var options = FirebaseOptions.builder()
                    .setCredentials(GoogleCredentials.fromStream(
                            new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))))
                    .build();
            return FirebaseMessaging.getInstance(FirebaseApp.initializeApp(options));
        } catch (Exception e) {
            // Never print the credential or the exception message (it can quote it).
            log.warn("Push notifications disabled: FIREBASE_SERVICE_ACCOUNT_JSON is invalid ({})",
                    e.getClass().getSimpleName());
            return null;
        }
    }
}
