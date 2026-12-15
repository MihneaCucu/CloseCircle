package com.closecircle.api.invitation;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RedeemInvitationRequest(@NotBlank @Size(max = 32) String code) {
}
