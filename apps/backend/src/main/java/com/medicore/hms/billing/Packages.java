package com.medicore.hms.billing;

import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.BaseEntity;
import com.medicore.hms.platform.FacilityScope;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.persistence.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.hibernate.annotations.SQLRestriction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;

@Entity
@Table(schema = "billing", name = "package")
@SQLRestriction("deleted_at is null")
class ServicePackage extends BaseEntity {

    String code;
    String name;
    BigDecimal price;
    BigDecimal gstRate;
    boolean active = true;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(schema = "billing", name = "package_item", joinColumns = @JoinColumn(name = "package_id"))
    Set<Covered> items = new HashSet<>();

    @Embeddable
    record Covered(UUID tariffId, int quantity) {}
}

interface ServicePackageRepository extends JpaRepository<ServicePackage, UUID> {
    boolean existsByCode(String code);

    List<ServicePackage> findByActiveTrueOrderByName();
}

@RestController
@RequestMapping("/api/v1/packages")
@Tag(name = "Billing packages")
class PackageController {

    record PackageLine(@NotNull UUID tariffId, @Min(1) @Max(999) int quantity) {}

    record PackageRequest(@NotBlank @Pattern(regexp = "[A-Z0-9-]{2,30}") String code, @NotBlank @Size(max = 120) String name,
                          @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal price,
                          @NotNull @Digits(integer = 2, fraction = 2) BigDecimal gstRate,
                          @NotEmpty @Size(max = 100) List<@Valid PackageLine> items) {}

    record PackageView(UUID id, String code, String name, BigDecimal price, BigDecimal gstRate) {
        static PackageView of(ServicePackage p) {
            return new PackageView(p.getId(), p.code, p.name, p.price, p.gstRate);
        }
    }

    private final ServicePackageRepository packages;
    private final TariffRepository tariffs;

    PackageController(ServicePackageRepository packages, TariffRepository tariffs) {
        this.packages = packages;
        this.tariffs = tariffs;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('billing.read')")
    List<PackageView> list() {
        return packages.findByActiveTrueOrderByName().stream().map(PackageView::of).toList();
    }

    @PostMapping
    @PreAuthorize("hasAuthority('tariff.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    PackageView create(@Valid @RequestBody PackageRequest req) {
        FacilityScope.require(null, "tariff.manage"); // one list for every facility
        if (!Set.of(0, 5, 12, 18, 28).contains(req.gstRate().intValue()) || req.gstRate().stripTrailingZeros().scale() > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_GST_RATE", "GST rate must be 0, 5, 12, 18 or 28 per cent");
        }
        if (packages.existsByCode(req.code())) throw new ApiException(HttpStatus.CONFLICT, "PACKAGE_CODE_TAKEN", "Package code already exists");
        if (tariffs.findAllById(req.items().stream().map(PackageLine::tariffId).distinct().toList()).size() != req.items().size()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNKNOWN_TARIFF", "Each service must exist and appear once");
        }
        ServicePackage p = new ServicePackage();
        p.code = req.code();
        p.name = req.name().trim();
        p.price = req.price();
        p.gstRate = req.gstRate();
        req.items().forEach(i -> p.items.add(new ServicePackage.Covered(i.tariffId(), i.quantity())));
        return PackageView.of(packages.save(p));
    }
}
