package com.closecircle.api.invitation;

import java.net.URI;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The email link: opens the app through its {@code closecircle://invite} deep link. Public, and reveals nothing. */
@RestController
public class InvitationLinkController {
    @GetMapping("/invite")
    public ResponseEntity<Void> open(@RequestParam String code) {
        // Only the characters of a code are passed on, so the redirect cannot be bent into something else.
        String safe = code.replaceAll("[^A-Za-z0-9-]", "");
        return ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.LOCATION, URI.create("closecircle://invite?code=" + safe).toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Referrer-Policy", "no-referrer")
                .build();
    }
}
