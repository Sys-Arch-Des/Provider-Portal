package com.roomscanner.pp.discount.api;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * Body to create a package or edit a draft. A package has a name and a percentage only.
 *
 * @param draft on create, {@code true} saves a draft instead of starting the package; ignored on edit
 */
public record PackageRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull
        @DecimalMin(value = "0", inclusive = false)
        @DecimalMax(value = "100")
        @Digits(integer = 3, fraction = 2)
        BigDecimal discountPercent,
        boolean draft) {
}
