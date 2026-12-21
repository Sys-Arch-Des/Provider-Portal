package com.roomscanner.pp.discount.api;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/** Body to edit a draft: name and percentage only. To start a draft, use {@code POST /packages/{id}/start}. */
public record PackageDraftRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull
        @DecimalMin(value = "0", inclusive = false)
        @DecimalMax(value = "90") // D23 in PP contract v0.6.1
        @Digits(integer = 3, fraction = 2)
        BigDecimal discountPercent) {
}
