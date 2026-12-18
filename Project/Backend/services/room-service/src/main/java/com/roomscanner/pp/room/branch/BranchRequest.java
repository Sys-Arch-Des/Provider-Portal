package com.roomscanner.pp.room.branch;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Body to create a branch. The country is not sent: it comes from the city. */
public record BranchRequest(
        @NotBlank @Size(max = 200) String name,
        @NotBlank @Size(max = 300) String addressLine,
        @NotBlank String cityCode,
        @NotBlank @Size(max = 16) String postcode,
        @NotNull @Pattern(regexp = "\\+?[0-9][0-9 ()-]{5,30}", message = "must be a phone number") String phone) {
}
