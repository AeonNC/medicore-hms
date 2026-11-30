package com.medicore.hms.inventory;

import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.identity.WitnessVerifier;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.CurrentUser;
import com.medicore.hms.platform.DocumentNumbers;
import com.medicore.hms.platform.Uuid7;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** Request/response shapes of the inventory API. */
final class InventoryApi {

    private InventoryApi() {}

    record WitnessInput(@NotBlank @Size(max = 100) String username, @NotBlank @Size(max = 200) String password) {}

    record ItemMasterRequest(@NotBlank @Pattern(regexp = "[A-Z0-9-]{2,30}") String code, @NotNull Item.Kind kind,
                       @NotBlank @Size(max = 120) String name, @Size(max = 120) String genericName,
                       @Pattern(regexp = "TABLET|CAPSULE|SYRUP|INJECTION|DROPS|OINTMENT|INHALER|OTHER") String form,
                       @Size(max = 40) String strength,
                       @NotNull @Pattern(regexp = "TAB|CAP|ML|VIAL|AMP|BOTTLE|TUBE|SACHET|PIECE|BOX") String unit,
                       @Pattern(regexp = "\\d{4,8}") String hsnCode, @NotNull BigDecimal gstRate,
                       @NotNull Item.Schedule schedule, @Min(0) int reorderLevel, boolean active) {}

    record ItemView(UUID id, String code, Item.Kind kind, String name, String genericName, String form, String strength, String unit,
                    String hsnCode, BigDecimal gstRate, Item.Schedule schedule, boolean controlled, int reorderLevel, boolean active, Long version) {
        static ItemView of(Item i) {
            return new ItemView(i.getId(), i.code, i.kind, i.name, i.genericName, i.form, i.strength, i.unit, i.hsnCode, i.gstRate,
                    i.schedule, i.schedule.controlled(), i.reorderLevel, i.active, i.getVersion());
        }
    }

    record SupplierRequest(@NotBlank @Size(max = 120) String name,
                           @Pattern(regexp = "\\d{2}[A-Z0-9]{13}", message = "must be a 15-character GSTIN") String gstin,
                           @Size(max = 20) String phone) {}

    record SupplierView(UUID id, String name, String gstin, String phone) {}

    record StoreRequest(@NotNull UUID facilityId, @NotBlank @Pattern(regexp = "[A-Z0-9-]{2,20}") String code,
                        @NotBlank @Size(max = 120) String name, @NotNull Store.Type type) {}

    record StoreView(UUID id, UUID facilityId, String code, String name, Store.Type type) {}

    record BatchStock(UUID batchId, String batchNo, LocalDate expiryDate, BigDecimal mrp, int quantity) {}

    record StockLine(UUID itemId, String code, String name, String genericName, String unit, String schedule, int reorderLevel,
                     int total, List<BatchStock> batches) {}

    record LedgerEntry(UUID id, Instant occurredAt, String itemName, String batchNo, String movement, int quantity, int balanceAfter,
                       String referenceType, UUID referenceId, String reason, String actorName, String witnessName) {}

    record Alert(String kind, UUID itemId, String itemName, String batchNo, LocalDate expiryDate, int quantity, int reorderLevel) {}

    record PoLineInput(@NotNull UUID itemId, @Min(1) @Max(100000) int quantity,
                       @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal unitPrice) {}

    record PoRequest(@NotNull UUID supplierId, @NotNull UUID storeId, @NotEmpty @Size(max = 100) List<@Valid PoLineInput> lines) {}

    record PoView(UUID id, String poNumber, UUID supplierId, UUID storeId, PurchaseOrder.Status status, Instant orderedAt,
                  List<PurchaseOrder.PoLine> lines, BigDecimal value, Long version) {
        static PoView of(PurchaseOrder p) {
            BigDecimal value = p.lines.stream().map(l -> l.unitPrice().multiply(BigDecimal.valueOf(l.quantity()))).reduce(BigDecimal.ZERO, BigDecimal::add);
            return new PoView(p.getId(), p.poNumber, p.supplierId, p.storeId, p.status, p.orderedAt, List.copyOf(p.lines), value, p.getVersion());
        }
    }

    record GrnLineInput(@NotNull UUID itemId, @NotBlank @Pattern(regexp = "[A-Za-z0-9/-]{1,30}") String batchNo,
                        @NotNull @Future LocalDate expiryDate, @Min(1) @Max(100000) int quantity,
                        @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal purchasePrice,
                        @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal mrp) {}

    record GrnRequest(UUID purchaseOrderId, @NotNull UUID supplierId, @NotNull UUID storeId, @NotBlank @Size(max = 40) String invoiceNumber,
                      @NotEmpty @Size(max = 100) List<@Valid GrnLineInput> lines) {}

    record GrnView(UUID id, String grnNumber, UUID purchaseOrderId, UUID supplierId, UUID storeId, String invoiceNumber,
                   Instant receivedAt, String receivedByName) {}

    record TransferLine(@NotNull UUID itemId, @Min(1) @Max(100000) int quantity) {}

    record TransferRequest(@NotNull UUID fromStoreId, @NotNull UUID toStoreId, @NotEmpty @Size(max = 100) List<@Valid TransferLine> lines,
                           @Valid WitnessInput witness) {}

    enum WastageReason { EXPIRED, DAMAGED, LOST, RECALLED }

    record WastageRequest(@NotNull UUID storeId, @NotNull UUID batchId, @Min(1) @Max(100000) int quantity, @NotNull WastageReason reason,
                          @Size(max = 200) String note, @Valid WitnessInput witness) {}
}

@RestController
@RequestMapping("/api/v1/inventory")
@Tag(name = "Inventory")
class InventoryController {

    private static final int EXPIRY_WARNING_DAYS = 90;

    private final ItemRepository items;
    private final SupplierRepository suppliers;
    private final StoreRepository stores;
    private final PurchaseOrderRepository orders;
    private final StockService stock;
    private final WitnessVerifier witnesses;
    private final DocumentNumbers numbers;
    private final JdbcClient jdbc;
    private final ZoneId zone;

    InventoryController(ItemRepository items, SupplierRepository suppliers, StoreRepository stores, PurchaseOrderRepository orders,
                        StockService stock, WitnessVerifier witnesses, DocumentNumbers numbers, JdbcClient jdbc,
                        @Value("${medicore.timezone}") String zone) {
        this.items = items;
        this.suppliers = suppliers;
        this.stores = stores;
        this.orders = orders;
        this.stock = stock;
        this.witnesses = witnesses;
        this.numbers = numbers;
        this.jdbc = jdbc;
        this.zone = ZoneId.of(zone);
    }

    // ---- masters -----------------------------------------------------------------------------------

    @GetMapping("/items")
    @PreAuthorize("hasAuthority('inventory.read') or hasAuthority('pharmacy.dispense')")
    List<InventoryApi.ItemView> items(@RequestParam(required = false) @Size(max = 60) String q) {
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        return items.findAll(Sort.by("name")).stream()
                .filter(i -> needle.isEmpty() || (i.name + " " + Objects.toString(i.genericName, "") + " " + i.code).toLowerCase(Locale.ROOT).contains(needle))
                .map(InventoryApi.ItemView::of).toList();
    }

    @PostMapping("/items")
    @PreAuthorize("hasAuthority('item.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    InventoryApi.ItemView createItem(@Valid @RequestBody InventoryApi.ItemMasterRequest req) {
        FacilityScope.require(null, "item.manage"); // shared by every facility
        if (items.existsByCode(req.code())) throw new ApiException(HttpStatus.CONFLICT, "ITEM_CODE_TAKEN", "Item code already exists");
        Item i = new Item();
        i.code = req.code();
        return InventoryApi.ItemView.of(items.save(apply(i, req)));
    }

    @PutMapping("/items/{id}")
    @PreAuthorize("hasAuthority('item.manage')")
    @Transactional
    InventoryApi.ItemView updateItem(@PathVariable UUID id, @Valid @RequestBody InventoryApi.ItemMasterRequest req) {
        FacilityScope.require(null, "item.manage"); // shared by every facility
        Item i = items.findById(id).orElseThrow(() -> ApiException.notFound("Item"));
        return InventoryApi.ItemView.of(items.saveAndFlush(apply(i, req)));
    }

    private static Item apply(Item i, InventoryApi.ItemMasterRequest req) {
        if (req.kind() == Item.Kind.DRUG && (req.genericName() == null || req.genericName().isBlank())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "GENERIC_REQUIRED", "Drugs need a generic name");
        }
        if (!Set.of(0, 5, 12, 18, 28).contains(req.gstRate().intValue()) || req.gstRate().stripTrailingZeros().scale() > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_GST_RATE", "GST rate must be 0, 5, 12, 18 or 28 per cent");
        }
        i.kind = req.kind();
        i.name = req.name().trim();
        i.genericName = req.genericName() == null ? null : req.genericName().trim();
        i.form = req.form();
        i.strength = req.strength();
        i.unit = req.unit();
        i.hsnCode = req.hsnCode();
        i.gstRate = req.gstRate();
        i.schedule = req.schedule();
        i.reorderLevel = req.reorderLevel();
        i.active = req.active();
        return i;
    }

    @GetMapping("/suppliers")
    @PreAuthorize("hasAuthority('inventory.read')")
    List<InventoryApi.SupplierView> suppliers() {
        return suppliers.findAll(Sort.by("name")).stream().map(s -> new InventoryApi.SupplierView(s.getId(), s.name, s.gstin, s.phone)).toList();
    }

    @PostMapping("/suppliers")
    @PreAuthorize("hasAuthority('item.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    InventoryApi.SupplierView createSupplier(@Valid @RequestBody InventoryApi.SupplierRequest req) {
        FacilityScope.require(null, "item.manage"); // shared by every facility
        Supplier s = new Supplier();
        s.name = req.name().trim();
        s.gstin = req.gstin();
        s.phone = req.phone();
        suppliers.save(s);
        return new InventoryApi.SupplierView(s.getId(), s.name, s.gstin, s.phone);
    }

    @GetMapping("/stores")
    @PreAuthorize("hasAuthority('inventory.read') or hasAuthority('pharmacy.dispense')")
    List<InventoryApi.StoreView> stores(@RequestParam UUID facilityId) {
        FacilityScope.require(facilityId, "inventory.read", "pharmacy.dispense");
        return stores.findByFacilityIdOrderByName(facilityId).stream()
                .map(s -> new InventoryApi.StoreView(s.getId(), s.facilityId, s.code, s.name, s.type)).toList();
    }

    @PostMapping("/stores")
    @PreAuthorize("hasAuthority('item.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    InventoryApi.StoreView createStore(@Valid @RequestBody InventoryApi.StoreRequest req) {
        FacilityScope.require(req.facilityId(), "item.manage");
        Store s = new Store();
        s.facilityId = req.facilityId();
        s.code = req.code();
        s.name = req.name().trim();
        s.type = req.type();
        stores.save(s);
        return new InventoryApi.StoreView(s.getId(), s.facilityId, s.code, s.name, s.type);
    }

    // ---- stock views -------------------------------------------------------------------------------

    @GetMapping("/stores/{storeId}/stock")
    @PreAuthorize("hasAuthority('inventory.read') or hasAuthority('pharmacy.dispense')")
    List<InventoryApi.StockLine> stock(@PathVariable UUID storeId) {
        requireStore(storeId, "inventory.read", "pharmacy.dispense");
        record Row(UUID itemId, String code, String name, String genericName, String unit, String schedule, int reorderLevel,
                   UUID batchId, String batchNo, LocalDate expiryDate, BigDecimal mrp, Integer quantity) {}
        List<Row> rows = jdbc.sql("""
                select i.id as item_id, i.code, i.name, i.generic_name, i.unit, i.schedule, i.reorder_level,
                       b.id as batch_id, b.batch_no, b.expiry_date, b.mrp, s.quantity
                from inventory.item i
                left join inventory.stock s on s.item_id = i.id and s.store_id = ? and s.quantity > 0
                left join inventory.batch b on b.id = s.batch_id
                where i.deleted_at is null and i.active
                order by i.name, b.expiry_date""").param(storeId).query(Row.class).list();
        Map<UUID, List<Row>> byItem = new LinkedHashMap<>();
        rows.forEach(r -> byItem.computeIfAbsent(r.itemId(), k -> new ArrayList<>()).add(r));
        return byItem.values().stream().map(list -> {
            Row f = list.getFirst();
            List<InventoryApi.BatchStock> batches = list.stream().filter(r -> r.batchId() != null)
                    .map(r -> new InventoryApi.BatchStock(r.batchId(), r.batchNo(), r.expiryDate(), r.mrp(), r.quantity())).toList();
            return new InventoryApi.StockLine(f.itemId(), f.code(), f.name(), f.genericName(), f.unit(), f.schedule(), f.reorderLevel(),
                    batches.stream().mapToInt(InventoryApi.BatchStock::quantity).sum(), batches);
        }).toList();
    }

    @GetMapping("/stores/{storeId}/ledger")
    @PreAuthorize("hasAuthority('inventory.read')")
    List<InventoryApi.LedgerEntry> ledger(@PathVariable UUID storeId, @RequestParam(required = false) UUID itemId,
                                          @RequestParam(defaultValue = "100") int limit) {
        requireStore(storeId, "inventory.read");
        return jdbc.sql("""
                select l.id, l.occurred_at, i.name as item_name, b.batch_no, l.movement, l.quantity, l.balance_after,
                       l.reference_type, l.reference_id, l.reason, l.actor_name, l.witness_name
                from inventory.stock_ledger l join inventory.item i on i.id = l.item_id join inventory.batch b on b.id = l.batch_id
                where l.store_id = ? and (cast(? as uuid) is null or l.item_id = ?)
                order by l.occurred_at desc limit ?""")
                .params(storeId, itemId, itemId, Math.clamp(limit, 1, 500)).query(InventoryApi.LedgerEntry.class).list();
    }

    /** Expired stock still on the shelf, batches expiring within 90 days, and items at or below their reorder level. */
    @GetMapping("/stores/{storeId}/alerts")
    @PreAuthorize("hasAuthority('inventory.read')")
    List<InventoryApi.Alert> alerts(@PathVariable UUID storeId) {
        requireStore(storeId, "inventory.read");
        LocalDate today = LocalDate.now(zone);
        List<InventoryApi.Alert> out = new ArrayList<>(jdbc.sql("""
                select case when b.expiry_date < ? then 'EXPIRED' else 'EXPIRING' end as kind, i.id as item_id, i.name as item_name,
                       b.batch_no, b.expiry_date, s.quantity, i.reorder_level
                from inventory.stock s join inventory.batch b on b.id = s.batch_id join inventory.item i on i.id = s.item_id
                where s.store_id = ? and s.quantity > 0 and b.expiry_date <= ?
                order by b.expiry_date""").params(today, storeId, today.plusDays(EXPIRY_WARNING_DAYS)).query(InventoryApi.Alert.class).list());
        out.addAll(jdbc.sql("""
                select 'LOW_STOCK' as kind, i.id as item_id, i.name as item_name, null as batch_no, null as expiry_date,
                       coalesce(sum(s.quantity) filter (where b.expiry_date >= ?), 0)::int as quantity, i.reorder_level
                from inventory.item i
                left join inventory.stock s on s.item_id = i.id and s.store_id = ?
                left join inventory.batch b on b.id = s.batch_id
                where i.deleted_at is null and i.active and i.reorder_level > 0
                group by i.id, i.name, i.reorder_level
                having coalesce(sum(s.quantity) filter (where b.expiry_date >= ?), 0) <= i.reorder_level
                order by i.name""").params(today, storeId, today).query(InventoryApi.Alert.class).list());
        return out;
    }

    // ---- purchasing --------------------------------------------------------------------------------

    @GetMapping("/purchase-orders")
    @PreAuthorize("hasAuthority('inventory.read')")
    List<InventoryApi.PoView> purchaseOrders(@RequestParam UUID storeId) {
        requireStore(storeId, "inventory.read");
        return orders.findByStoreIdOrderByCreatedAtDesc(storeId).stream().map(InventoryApi.PoView::of).toList();
    }

    @PostMapping("/purchase-orders")
    @PreAuthorize("hasAuthority('purchase.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    InventoryApi.PoView createPurchaseOrder(@Valid @RequestBody InventoryApi.PoRequest req) {
        if (!suppliers.existsById(req.supplierId())) throw ApiException.notFound("Supplier");
        requireStore(req.storeId(), "purchase.manage");
        PurchaseOrder p = new PurchaseOrder();
        p.supplierId = req.supplierId();
        p.storeId = req.storeId();
        req.lines().forEach(l -> {
            stock.item(l.itemId());
            p.lines.add(new PurchaseOrder.PoLine(l.itemId(), l.quantity(), l.unitPrice(), 0));
        });
        return InventoryApi.PoView.of(orders.save(p));
    }

    @PostMapping("/purchase-orders/{id}/order")
    @PreAuthorize("hasAuthority('purchase.manage')")
    @Transactional
    InventoryApi.PoView order(@PathVariable UUID id) {
        PurchaseOrder p = orders.findById(id).orElseThrow(() -> ApiException.notFound("Purchase order"));
        requireStore(p.storeId, "purchase.manage");
        p.require(PurchaseOrder.Status.DRAFT);
        p.poNumber = numbers.next("PO");
        p.status = PurchaseOrder.Status.ORDERED;
        p.orderedAt = Instant.now();
        return InventoryApi.PoView.of(p);
    }

    @PostMapping("/purchase-orders/{id}/cancel")
    @PreAuthorize("hasAuthority('purchase.manage')")
    @Transactional
    InventoryApi.PoView cancel(@PathVariable UUID id) {
        PurchaseOrder p = orders.findById(id).orElseThrow(() -> ApiException.notFound("Purchase order"));
        requireStore(p.storeId, "purchase.manage");
        p.require(PurchaseOrder.Status.DRAFT, PurchaseOrder.Status.ORDERED);
        p.status = PurchaseOrder.Status.CANCELLED;
        return InventoryApi.PoView.of(p);
    }

    /** Goods receipt: creates batches, adds stock, and (against a PO) refuses to receive more than was ordered. */
    @PostMapping("/grns")
    @PreAuthorize("hasAuthority('grn.receive')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    InventoryApi.GrnView receive(@Valid @RequestBody InventoryApi.GrnRequest req) {
        requireStore(req.storeId(), "grn.receive");
        PurchaseOrder po = null;
        if (req.purchaseOrderId() != null) {
            po = orders.findById(req.purchaseOrderId()).orElseThrow(() -> ApiException.notFound("Purchase order"));
            po.require(PurchaseOrder.Status.ORDERED, PurchaseOrder.Status.PARTIALLY_RECEIVED);
            if (!po.supplierId.equals(req.supplierId()) || !po.storeId.equals(req.storeId())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "PO_MISMATCH", "Supplier and store must match the purchase order");
            }
        }
        UUID grnId = Uuid7.next();
        String grnNumber = numbers.next("GRN");
        jdbc.sql("""
                insert into inventory.grn (id, grn_number, purchase_order_id, supplier_id, store_id, invoice_number, received_by_name, created_by)
                values (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(grnId, grnNumber, req.purchaseOrderId(), req.supplierId(), req.storeId(), req.invoiceNumber().trim(),
                        CurrentUser.name(), CurrentUser.id().orElse(null)).update();
        int lineNo = 0;
        for (InventoryApi.GrnLineInput l : req.lines()) {
            if (po != null) receiveAgainst(po, l);
            UUID batch = stock.batch(l.itemId(), l.batchNo().trim().toUpperCase(), l.expiryDate(), l.mrp(), l.purchasePrice(), req.supplierId());
            stock.receive(req.storeId(), batch, l.quantity(), new StockService.Movement("GRN_IN", "GRN", grnId, null, null, null));
            jdbc.sql("insert into inventory.grn_line (grn_id, line_no, item_id, batch_id, quantity, purchase_price) values (?, ?, ?, ?, ?, ?)")
                    .params(grnId, lineNo++, l.itemId(), batch, l.quantity(), l.purchasePrice()).update();
        }
        if (po != null) {
            po.status = po.lines.stream().allMatch(x -> x.received() >= x.quantity())
                    ? PurchaseOrder.Status.RECEIVED : PurchaseOrder.Status.PARTIALLY_RECEIVED;
        }
        return new InventoryApi.GrnView(grnId, grnNumber, req.purchaseOrderId(), req.supplierId(), req.storeId(), req.invoiceNumber().trim(),
                Instant.now(), CurrentUser.name());
    }

    private static void receiveAgainst(PurchaseOrder po, InventoryApi.GrnLineInput l) {
        for (int i = 0; i < po.lines.size(); i++) {
            PurchaseOrder.PoLine line = po.lines.get(i);
            if (line.itemId().equals(l.itemId()) && line.received() < line.quantity()) {
                if (line.received() + l.quantity() > line.quantity()) {
                    throw new ApiException(HttpStatus.CONFLICT, "OVER_RECEIPT", "Receiving more than ordered (%d of %d outstanding)"
                            .formatted(line.quantity() - line.received(), line.quantity()));
                }
                po.lines.set(i, new PurchaseOrder.PoLine(line.itemId(), line.quantity(), line.unitPrice(), line.received() + l.quantity()));
                return;
            }
        }
        throw new ApiException(HttpStatus.CONFLICT, "NOT_ON_PO", "Item is not outstanding on this purchase order");
    }

    @GetMapping("/grns")
    @PreAuthorize("hasAuthority('inventory.read')")
    List<InventoryApi.GrnView> grns(@RequestParam UUID storeId) {
        requireStore(storeId, "inventory.read");
        return jdbc.sql("""
                select id, grn_number, purchase_order_id, supplier_id, store_id, invoice_number, received_at, received_by_name
                from inventory.grn where store_id = ? order by received_at desc limit 200""")
                .param(storeId).query(InventoryApi.GrnView.class).list();
    }

    // ---- movements ---------------------------------------------------------------------------------

    /** Moves stock FEFO from one store to another, batch by batch, in one transaction. */
    @PostMapping("/transfers")
    @PreAuthorize("hasAuthority('stock.transfer')")
    @Transactional
    List<StockService.Allocation> transfer(@Valid @RequestBody InventoryApi.TransferRequest req) {
        if (req.fromStoreId().equals(req.toStoreId())) throw new ApiException(HttpStatus.BAD_REQUEST, "SAME_STORE", "Choose two different stores");
        requireStore(req.fromStoreId(), "stock.transfer");
        requireStore(req.toStoreId(), "stock.transfer");
        StockService.Witness witness = witness(req.witness(), req.fromStoreId());
        UUID transferId = Uuid7.next();
        List<StockService.Allocation> moved = new ArrayList<>();
        for (InventoryApi.TransferLine l : req.lines()) {
            var out = stock.issue(req.fromStoreId(), l.itemId(), l.quantity(),
                    new StockService.Movement("TRANSFER_OUT", "Transfer", transferId, null, null, witness));
            out.forEach(a -> stock.receive(req.toStoreId(), a.batchId(), a.quantity(),
                    new StockService.Movement("TRANSFER_IN", "Transfer", transferId, null, null, witness)));
            moved.addAll(out);
        }
        return moved;
    }

    @PostMapping("/wastage")
    @PreAuthorize("hasAuthority('stock.wastage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void wastage(@Valid @RequestBody InventoryApi.WastageRequest req) {
        requireStore(req.storeId(), "stock.wastage");
        String reason = req.reason() + (req.note() == null || req.note().isBlank() ? "" : ": " + req.note().trim());
        stock.removeFromBatch(req.storeId(), req.batchId(), req.quantity(),
                new StockService.Movement("WASTAGE_OUT", "Wastage", null, null, reason, witness(req.witness(), req.storeId())));
    }

    private void requireStore(UUID storeId, String... anyOf) {
        FacilityScope.require(stock.storeFacility(storeId), anyOf);
    }

    private StockService.Witness witness(InventoryApi.WitnessInput w, UUID storeId) {
        if (w == null) return null;
        var v = witnesses.verify(w.username(), w.password(), stock.storeFacility(storeId));
        return new StockService.Witness(v.userId(), v.name());
    }
}
