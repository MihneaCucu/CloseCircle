package com.closecircle.api.zone;

import java.util.UUID;

import com.closecircle.api.pagination.PageResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The caller is always taken from the token ("sub"); their role is checked against the database. */
@RestController
@RequestMapping("/api/v1/groups/{groupId}/zones")
public class ZoneController {
    private final ZoneService zoneService;

    public ZoneController(ZoneService zoneService) {
        this.zoneService = zoneService;
    }

    /** Any member of the group. */
    @GetMapping
    public PageResponse<ZoneResponse> list(@PathVariable UUID groupId, @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        return zoneService.list(groupId, currentUserId(jwt), limit, cursor);
    }

    /** Owner or admin. */
    @PostMapping(consumes = "application/json")
    @ResponseStatus(HttpStatus.CREATED)
    public ZoneResponse create(@PathVariable UUID groupId, @AuthenticationPrincipal Jwt jwt,
            @RequestBody JsonNode body) {
        return zoneService.create(groupId, currentUserId(jwt), ZoneRequest.forCreate(body));
    }

    /** Owner or admin; changes only the fields that are sent. */
    @PatchMapping(path = "/{zoneId}", consumes = "application/json")
    public ZoneResponse update(@PathVariable UUID groupId, @PathVariable UUID zoneId,
            @AuthenticationPrincipal Jwt jwt, @RequestBody JsonNode body) {
        return zoneService.update(groupId, zoneId, currentUserId(jwt), ZoneRequest.forUpdate(body));
    }

    /** Owner or admin. */
    @DeleteMapping("/{zoneId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID groupId, @PathVariable UUID zoneId, @AuthenticationPrincipal Jwt jwt) {
        zoneService.delete(groupId, zoneId, currentUserId(jwt));
    }

    private static UUID currentUserId(Jwt jwt) {
        // SecurityConfig has already verified that "sub" is a UUID.
        return UUID.fromString(jwt.getSubject());
    }
}
