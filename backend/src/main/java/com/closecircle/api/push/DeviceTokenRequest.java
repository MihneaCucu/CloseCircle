package com.closecircle.api.push;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record DeviceTokenRequest(@NotBlank @Size(min = 20, max = 4096) String fcmToken) {
}
