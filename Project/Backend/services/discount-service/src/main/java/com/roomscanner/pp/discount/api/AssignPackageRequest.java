package com.roomscanner.pp.discount.api;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** Body to give a room a package. */
public record AssignPackageRequest(@NotNull UUID packageId) {
}
