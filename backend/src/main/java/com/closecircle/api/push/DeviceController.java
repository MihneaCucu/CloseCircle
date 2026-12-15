package com.closecircle.api.push;

import java.util.UUID;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The phone tells the server where to push; the owner is always taken from the token. */
@RestController
@RequestMapping("/api/v1/devices")
public class DeviceController {
    private final JdbcTemplate jdbc;

    public DeviceController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Idempotent: registering a known token only moves it to the caller. */
    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void register(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody DeviceTokenRequest request) {
        jdbc.update("""
                INSERT INTO device_tokens (fcm_token, user_id) VALUES (?, ?)
                ON CONFLICT (fcm_token) DO UPDATE SET user_id = EXCLUDED.user_id, updated_at = now()
                """, request.fcmToken(), UUID.fromString(jwt.getSubject()));
    }

    /** Idempotent; only the caller's own registration is removed. */
    @PostMapping("/unregister")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unregister(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody DeviceTokenRequest request) {
        jdbc.update("DELETE FROM device_tokens WHERE fcm_token = ? AND user_id = ?", request.fcmToken(),
                UUID.fromString(jwt.getSubject()));
    }
}
