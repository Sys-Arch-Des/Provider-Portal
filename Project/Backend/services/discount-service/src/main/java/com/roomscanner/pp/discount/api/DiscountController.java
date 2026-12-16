package com.roomscanner.pp.discount.api;

import com.roomscanner.pp.discount.service.DiscountService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Discount packages and room policies (PP-DISCOUNT-S01, S02), reached through the Gateway on {@code /api/v1/discounts/**}.
 *
 * <p>The provider comes from the {@value #PROVIDER_HEADER} header. In Sprint 1 the Gateway sets it from a dev
 * account (M2-02); in Sprint 2 the Gateway's JWE filter sets it from the token. It is never read from the body.
 */
@RestController
@RequestMapping("/api/v1/discounts")
public class DiscountController {

    static final String PROVIDER_HEADER = "X-Provider-Id";

    private final DiscountService service;

    public DiscountController(DiscountService service) {
        this.service = service;
    }

    // ---- Packages ----

    @GetMapping("/packages")
    public List<PackageResponse> listPackages(@RequestHeader(PROVIDER_HEADER) UUID providerId) {
        return service.listPackages(providerId).stream().map(PackageResponse::from).toList();
    }

    @GetMapping("/packages/{packageId}")
    public PackageResponse getPackage(@RequestHeader(PROVIDER_HEADER) UUID providerId,
                                      @PathVariable UUID packageId) {
        return PackageResponse.from(service.getPackage(providerId, packageId));
    }

    /** Create a package: started straight away, or saved as a draft when {@code draft} is true. */
    @PostMapping("/packages")
    public ResponseEntity<PackageResponse> createPackage(@RequestHeader(PROVIDER_HEADER) UUID providerId,
                                                         @Valid @RequestBody PackageRequest body) {
        var created = service.createPackage(providerId, body.name(), body.discountPercent(), body.draft());
        return ResponseEntity.status(HttpStatus.CREATED).body(PackageResponse.from(created));
    }

    /** Save changes to a draft. */
    @PutMapping("/packages/{packageId}")
    public PackageResponse updateDraft(@RequestHeader(PROVIDER_HEADER) UUID providerId,
                                       @PathVariable UUID packageId,
                                       @Valid @RequestBody PackageDraftRequest body) {
        return PackageResponse.from(service.updateDraft(providerId, packageId, body.name(), body.discountPercent()));
    }

    @PostMapping("/packages/{packageId}/start")
    public PackageResponse startPackage(@RequestHeader(PROVIDER_HEADER) UUID providerId,
                                        @PathVariable UUID packageId) {
        return PackageResponse.from(service.startPackage(providerId, packageId));
    }

    @PostMapping("/packages/{packageId}/end")
    public PackageResponse endPackage(@RequestHeader(PROVIDER_HEADER) UUID providerId,
                                      @PathVariable UUID packageId) {
        return PackageResponse.from(service.endPackage(providerId, packageId));
    }

    // ---- Room policies ----

    @GetMapping("/rooms")
    public List<RoomPolicyResponse> listRoomPolicies(@RequestHeader(PROVIDER_HEADER) UUID providerId) {
        return service.listRoomPolicies(providerId).stream().map(RoomPolicyResponse::from).toList();
    }

    /** Give a room a package, replacing the one it had. */
    @PutMapping("/rooms/{roomId}/package")
    public RoomPolicyResponse assignPackage(@RequestHeader(PROVIDER_HEADER) UUID providerId,
                                            @PathVariable UUID roomId,
                                            @Valid @RequestBody AssignPackageRequest body) {
        return RoomPolicyResponse.from(service.assignPackage(providerId, roomId, body.packageId()));
    }

    @DeleteMapping("/rooms/{roomId}/package")
    public ResponseEntity<Void> unassignPackage(@RequestHeader(PROVIDER_HEADER) UUID providerId,
                                                @PathVariable UUID roomId) {
        service.unassignPackage(providerId, roomId);
        return ResponseEntity.noContent().build();
    }
}
