package com.medicore.hms.inventory;

import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.CurrentUser;
import com.medicore.hms.platform.Uuid7;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * The only way stock changes. Every change locks the item's stock rows in the store, updates quantities and appends a
 * ledger row with the item's new balance. Issues follow FEFO (first expiry, first out) and never use expired batches.
 * Controlled drugs (NDPS / Schedule X) need {@code controlled.dispense} and a witness for every movement out.
 */
@Service
public class StockService {

    public record Witness(UUID userId, String name) {}

    public record Allocation(UUID batchId, String batchNo, LocalDate expiryDate, BigDecimal mrp, int quantity) {}

    public record ItemInfo(UUID id, String code, String name, String genericName, String strength, String form, String unit,
                           BigDecimal gstRate, String schedule, boolean controlled) {}

    /** Who and why, recorded on every ledger row. */
    public record Movement(String type, String referenceType, UUID referenceId, UUID patientId, String reason, Witness witness) {}

    private record Row(UUID batchId, String batchNo, LocalDate expiryDate, BigDecimal mrp, int quantity) {}

    private final JdbcClient jdbc;
    private final ItemRepository items;
    private final ZoneId zone;

    StockService(JdbcClient jdbc, ItemRepository items, @Value("${medicore.timezone}") String zone) {
        this.jdbc = jdbc;
        this.items = items;
        this.zone = ZoneId.of(zone);
    }

    public ItemInfo item(UUID id) {
        Item i = items.findById(id).filter(x -> x.active).orElseThrow(() -> ApiException.notFound("Item"));
        return new ItemInfo(i.getId(), i.code, i.name, i.genericName, i.strength, i.form, i.unit, i.gstRate, i.schedule.name(), i.schedule.controlled());
    }

    /** FEFO issue across batches. Throws INSUFFICIENT_STOCK (with the usable quantity) rather than going negative. */
    @Transactional
    public List<Allocation> issue(UUID storeId, UUID itemId, int quantity, Movement m) {
        return issue(storeId, itemId, quantity, m, true);
    }

    /**
     * A nurse giving a controlled drug from ward stock. The witness is still required, but the nurse needs no dispensing
     * permission: dispensing is a pharmacy act, and this is the ward using what it already holds.
     */
    @Transactional
    public List<Allocation> issueForAdministration(UUID storeId, UUID itemId, int quantity, Movement m) {
        if (item(itemId).controlled() && m.witness() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "WITNESS_REQUIRED", "Controlled drug: a second person must witness this");
        }
        return issue(storeId, itemId, quantity, m, false);
    }

    private List<Allocation> issue(UUID storeId, UUID itemId, int quantity, Movement m, boolean checkPermission) {
        ItemInfo item = item(itemId);
        if (checkPermission) checkControlled(storeId, item, m);
        List<Row> rows = lock(storeId, itemId);
        LocalDate today = LocalDate.now(zone);
        int usable = rows.stream().filter(r -> !r.expiryDate().isBefore(today)).mapToInt(Row::quantity).sum();
        if (usable < quantity) {
            throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK", "Only %d %s of %s in stock".formatted(usable, item.unit(), item.name()),
                    Map.of("available", usable));
        }
        int balance = rows.stream().mapToInt(Row::quantity).sum();
        List<Allocation> out = new ArrayList<>();
        int left = quantity;
        for (Row r : rows) {
            if (left == 0) break;
            if (r.expiryDate().isBefore(today) || r.quantity() == 0) continue;
            int take = Math.min(left, r.quantity());
            balance -= take;
            change(storeId, itemId, r.batchId(), -take, balance, m);
            out.add(new Allocation(r.batchId(), r.batchNo(), r.expiryDate(), r.mrp(), take));
            left -= take;
        }
        return out;
    }

    /** Removes from one named batch (wastage of an expired or damaged batch). */
    @Transactional
    public void removeFromBatch(UUID storeId, UUID batchId, int quantity, Movement m) {
        UUID itemId = itemOf(batchId);
        checkControlled(storeId, item(itemId), m);
        List<Row> rows = lock(storeId, itemId);
        Row r = rows.stream().filter(x -> x.batchId().equals(batchId)).findFirst().orElseThrow(() -> ApiException.notFound("Stock of this batch"));
        if (r.quantity() < quantity) {
            throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK", "Only %d left in batch %s".formatted(r.quantity(), r.batchNo()),
                    Map.of("available", r.quantity()));
        }
        change(storeId, itemId, batchId, -quantity, rows.stream().mapToInt(Row::quantity).sum() - quantity, m);
    }

    /** The facility a store belongs to: what every store-bound permission is checked against. */
    @Transactional(readOnly = true)
    public UUID storeFacility(UUID storeId) {
        return jdbc.sql("select facility_id from inventory.store where id = ?").param(storeId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Store"));
    }

    /** Adds to a batch in a store (GRN, transfer in, patient return). */
    @Transactional
    public void receive(UUID storeId, UUID batchId, int quantity, Movement m) {
        UUID itemId = itemOf(batchId);
        if (item(itemId).controlled() && m.witness() == null && !"GRN_IN".equals(m.type())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "WITNESS_REQUIRED", "Controlled drug: a second person must witness this");
        }
        int balance = lock(storeId, itemId).stream().mapToInt(Row::quantity).sum() + quantity;
        jdbc.sql("""
                insert into inventory.stock (store_id, batch_id, item_id, quantity) values (?, ?, ?, 0)
                on conflict (store_id, batch_id) do nothing""").params(storeId, batchId, itemId).update();
        change(storeId, itemId, batchId, quantity, balance, m);
    }

    /** Finds or creates a batch. The same batch number must always carry the same expiry. */
    @Transactional
    public UUID batch(UUID itemId, String batchNo, LocalDate expiry, BigDecimal mrp, BigDecimal purchasePrice, UUID supplierId) {
        item(itemId);
        var existing = jdbc.sql("select id, expiry_date from inventory.batch where item_id = ? and batch_no = ?")
                .params(itemId, batchNo).query((rs, i) -> Map.entry(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class))).optional();
        if (existing.isPresent()) {
            if (!existing.get().getValue().equals(expiry)) {
                throw new ApiException(HttpStatus.CONFLICT, "BATCH_MISMATCH", "Batch " + batchNo + " is already recorded with expiry " + existing.get().getValue());
            }
            return existing.get().getKey();
        }
        UUID id = Uuid7.next();
        jdbc.sql("""
                insert into inventory.batch (id, item_id, batch_no, expiry_date, mrp, purchase_price, supplier_id)
                values (?, ?, ?, ?, ?, ?, ?)""").params(id, itemId, batchNo, expiry, mrp, purchasePrice, supplierId).update();
        return id;
    }

    private void checkControlled(UUID storeId, ItemInfo item, Movement m) {
        if (!item.controlled()) return;
        if (!FacilityScope.allows(storeFacility(storeId), "controlled.dispense")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CONTROLLED_DRUG", "You are not authorised to issue NDPS / Schedule X drugs");
        }
        if (m.witness() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "WITNESS_REQUIRED", "Controlled drug: a second person must witness this");
        }
    }

    /** Locks every stock row of the item in the store (even empty ones) so concurrent movements serialise. */
    private List<Row> lock(UUID storeId, UUID itemId) {
        return jdbc.sql("""
                select s.batch_id, b.batch_no, b.expiry_date, b.mrp, s.quantity
                from inventory.stock s join inventory.batch b on b.id = s.batch_id
                where s.store_id = ? and s.item_id = ?
                order by b.expiry_date, b.batch_no
                for update of s""").params(storeId, itemId).query(Row.class).list();
    }

    private void change(UUID storeId, UUID itemId, UUID batchId, int delta, int balanceAfter, Movement m) {
        jdbc.sql("update inventory.stock set quantity = quantity + ? where store_id = ? and batch_id = ?").params(delta, storeId, batchId).update();
        jdbc.sql("""
                insert into inventory.stock_ledger (id, store_id, item_id, batch_id, movement, quantity, balance_after, reference_type,
                    reference_id, patient_id, reason, actor_id, actor_name, witness_id, witness_name)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(Uuid7.next(), storeId, itemId, batchId, m.type(), delta, balanceAfter, m.referenceType(), m.referenceId(),
                        m.patientId(), m.reason(), CurrentUser.id().orElse(null), CurrentUser.name(),
                        m.witness() == null ? null : m.witness().userId(), m.witness() == null ? null : m.witness().name())
                .update();
    }

    private UUID itemOf(UUID batchId) {
        return jdbc.sql("select item_id from inventory.batch where id = ?").param(batchId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Batch"));
    }
}
