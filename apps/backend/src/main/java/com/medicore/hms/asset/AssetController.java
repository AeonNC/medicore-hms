package com.medicore.hms.asset;

import com.medicore.hms.platform.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/assets")
@Tag(name = "Assets")
class AssetController {

    enum EventType { SERVICE, REPAIR, MOVE, RETIRE }

    record AssetRequest(@NotNull UUID facilityId, @NotBlank @Size(max = 120) String name, @NotNull Asset.Category category,
                        @Size(max = 120) String location, @Size(max = 60) String serialNumber, LocalDate purchasedOn,
                        @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal cost, LocalDate warrantyUntil,
                        LocalDate nextServiceDue) {}

    record AssetEventRequest(@NotNull EventType type, @NotBlank @Size(max = 300) String note, @Size(max = 120) String location,
                             LocalDate nextServiceDue) {}

    record AssetEventView(EventType type, String note, String by, Instant at) {}

    record AssetView(UUID id, String tag, String name, Asset.Category category, String location, String serialNumber,
                     LocalDate purchasedOn, BigDecimal cost, LocalDate warrantyUntil, LocalDate nextServiceDue, Asset.Status status,
                     List<AssetEventView> history) {}

    private final AssetRepository assets;
    private final DocumentNumbers numbers;
    private final JdbcClient jdbc;

    AssetController(AssetRepository assets, DocumentNumbers numbers, JdbcClient jdbc) {
        this.assets = assets;
        this.numbers = numbers;
        this.jdbc = jdbc;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('asset.read')")
    List<AssetView> list(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "asset.read");
        return assets.findByFacilityIdOrderByName(facilityId).stream().map(this::view).toList();
    }

    @PostMapping
    @PreAuthorize("hasAuthority('asset.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    AssetView create(@Valid @RequestBody AssetRequest req) {
        FacilityScope.require(req.facilityId(), "asset.manage");
        Asset a = new Asset();
        a.tag = numbers.next("AST");
        a.facilityId = req.facilityId();
        a.name = req.name().trim();
        a.category = req.category();
        a.location = req.location();
        a.serialNumber = req.serialNumber();
        a.purchasedOn = req.purchasedOn();
        a.cost = req.cost();
        a.warrantyUntil = req.warrantyUntil();
        a.nextServiceDue = req.nextServiceDue();
        return view(assets.saveAndFlush(a));
    }

    @PostMapping("/{id}/events")
    @PreAuthorize("hasAuthority('asset.manage')")
    @Transactional
    AssetView record(@PathVariable UUID id, @Valid @RequestBody AssetEventRequest req) {
        Asset a = assets.findById(id).orElseThrow(() -> ApiException.notFound("Asset"));
        FacilityScope.require(a.facilityId, "asset.manage");
        if (a.status == Asset.Status.RETIRED) throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATE", "The asset is retired");
        switch (req.type()) {
            case SERVICE -> a.status = Asset.Status.IN_USE;
            case REPAIR -> a.status = Asset.Status.UNDER_REPAIR;
            case RETIRE -> a.status = Asset.Status.RETIRED;
            case MOVE -> {
                if (req.location() == null || req.location().isBlank()) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "LOCATION_REQUIRED", "Say where it moved to");
                }
                a.location = req.location().trim();
            }
        }
        if (req.nextServiceDue() != null) a.nextServiceDue = req.nextServiceDue();
        assets.saveAndFlush(a);
        jdbc.sql("insert into asset.asset_event (id, asset_id, type, note, by_name) values (?, ?, ?, ?, ?)")
                .params(Uuid7.next(), id, req.type().name(), req.note().trim(), CurrentUser.name()).update();
        return view(a);
    }

    private AssetView view(Asset a) {
        List<AssetEventView> history = jdbc.sql("select type, note, by_name, happened_at from asset.asset_event where asset_id = ? order by happened_at")
                .param(a.getId()).query((rs, i) -> new AssetEventView(EventType.valueOf(rs.getString("type")), rs.getString("note"),
                        rs.getString("by_name"), rs.getObject("happened_at", Timestamp.class).toInstant())).list();
        return new AssetView(a.getId(), a.tag, a.name, a.category, a.location, a.serialNumber, a.purchasedOn, a.cost, a.warrantyUntil,
                a.nextServiceDue, a.status, history);
    }
}
