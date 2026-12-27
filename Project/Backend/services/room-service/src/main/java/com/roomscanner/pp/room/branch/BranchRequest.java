package com.roomscanner.pp.room.branch;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Body to create a branch ("2.4 Add a property"). The country is not sent: it comes from the city. District, postcode
 * and phone are optional; a blank one is saved as none.
 */
public record BranchRequest(
        @NotBlank @Size(max = 200) String name,
        @NotBlank @Size(max = 300) String addressLine,
        @Size(max = 100) String district,
        @NotBlank String cityCode,
        @Size(max = 16) String postcode,
        @Pattern(regexp = "|\\+?[0-9][0-9 ()-]{5,30}", message = "must be a phone number") String phone) {
}
