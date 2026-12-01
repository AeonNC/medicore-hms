package com.medicore.hms.inventory;

import com.medicore.hms.identity.WitnessVerifier;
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
import java.util.*;

/** Sending named batches back to where they came from. Stock still changes only through {@link StockService}. */
@RestController
@RequestMapping("/api/v1/inventory/supplier-returns")
@Tag(name = "Supplier returns")
class SupplierReturnController {

    record SupplierReturnLine(@NotNull UUID batchId, @Min(1) @Max(100000) int quantity) {}

    record SupplierReturnRequest(@NotNull UUID supplierId, @NotNull UUID storeId, @NotBlank @Size(max = 200) String reason,
                                 @NotEmpty @Size(max = 100) List<@Valid SupplierReturnLine> lines,
                                 @Valid InventoryApi.WitnessInput witness) {}

    record SupplierReturnView(UUID id, String returnNumber, String supplierName, String reason, BigDecimal value, String returnedBy,
                              Instant returnedAt) {}

    private final StockService stock;
    private final WitnessVerifier witnesses;
    private final DocumentNumbers numbers;
    private final JdbcClient jdbc;

    SupplierReturnController(StockService stock, WitnessVerifier witnesses, DocumentNumbers numbers, JdbcClient jdbc) {
        this.stock = stock;
        this.witnesses = witnesses;
        this.numbers = numbers;
        this.jdbc = jdbc;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('inventory.read')")
    List<SupplierReturnView> list(@RequestParam UUID storeId) {
        FacilityScope.require(stock.storeFacility(storeId), "inventory.read");
        return find("r.store_id = ?", storeId);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('purchase.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    SupplierReturnView create(@Valid @RequestBody SupplierReturnRequest req) {
        UUID facility = stock.storeFacility(req.storeId());
        FacilityScope.require(facility, "purchase.manage");
        StockService.Witness witness = null;
        if (req.witness() != null) { // checked before any stock row is locked
            var v = witnesses.verify(req.witness().username(), req.witness().password(), facility);
            witness = new StockService.Witness(v.userId(), v.name());
        }
        UUID id = Uuid7.next();
        BigDecimal value = BigDecimal.ZERO;
        for (SupplierReturnLine line : req.lines()) {
            var batch = jdbc.sql("select supplier_id, purchase_price from inventory.batch where id = ?").param(line.batchId())
                    .query((rs, i) -> new Object[]{rs.getObject("supplier_id", UUID.class), rs.getBigDecimal("purchase_price")})
                    .optional().orElseThrow(() -> ApiException.notFound("Batch"));
            if (batch[0] != null && !batch[0].equals(req.supplierId())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "WRONG_SUPPLIER", "This batch came from another supplier");
            }
            value = value.add(((BigDecimal) batch[1]).multiply(BigDecimal.valueOf(line.quantity())));
        }
        jdbc.sql("""
                insert into inventory.supplier_return (id, return_number, supplier_id, store_id, reason, value, returned_by_name)
                values (?, ?, ?, ?, ?, ?, ?)""")
                .params(id, numbers.next("SRN"), req.supplierId(), req.storeId(), req.reason().trim(), value, CurrentUser.name()).update();
        for (SupplierReturnLine line : req.lines()) {
            stock.removeFromBatch(req.storeId(), line.batchId(), line.quantity(),
                    new StockService.Movement("SUPPLIER_RETURN_OUT", "SupplierReturn", id, null, req.reason().trim(), witness));
            jdbc.sql("insert into inventory.supplier_return_line (return_id, batch_id, quantity) values (?, ?, ?)")
                    .params(id, line.batchId(), line.quantity()).update();
        }
        return find("r.id = ?", id).getFirst();
    }

    private List<SupplierReturnView> find(String where, UUID value) {
        return jdbc.sql("""
                select r.id, r.return_number, s.name, r.reason, r.value, r.returned_by_name, r.returned_at
                from inventory.supplier_return r join inventory.supplier s on s.id = r.supplier_id
                where %s order by r.returned_at desc limit 200""".formatted(where)).param(value)
                .query((rs, i) -> new SupplierReturnView(rs.getObject("id", UUID.class), rs.getString("return_number"), rs.getString("name"),
                        rs.getString("reason"), rs.getBigDecimal("value"), rs.getString("returned_by_name"),
                        rs.getObject("returned_at", Timestamp.class).toInstant()))
                .list();
    }
}
