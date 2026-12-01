package com.medicore.hms.inventory;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Whether a drug and a recorded allergy may be the same thing, using the item master to get from a brand to its generic
 * name. It does not know drug classes: that needs a drug knowledge base.
 */
@Service
public class DrugNames {

    private final JdbcClient jdbc;

    DrugNames(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public boolean mayBeSame(String drug, String allergy) {
        Set<String> allergyNames = namesOf(allergy);
        return namesOf(drug).stream().anyMatch(d -> allergyNames.stream().anyMatch(a -> d.contains(a) || a.contains(d)));
    }

    /** True if the item master has an NDPS or Schedule X item of this name or generic. */
    @Transactional(readOnly = true)
    public boolean isControlled(String drug) {
        String name = drug.toLowerCase(Locale.ROOT).trim();
        return name.length() >= 4 && jdbc.sql("""
                select exists (select 1 from inventory.item where deleted_at is null and schedule in ('X', 'NDPS')
                    and (strpos(lower(name), ?) > 0 or lower(generic_name) = ?))""").params(name, name).query(Boolean.class).single();
    }

    /** The name as written, plus the generic names of items that carry it. */
    private Set<String> namesOf(String written) {
        String name = written.toLowerCase(Locale.ROOT).trim();
        Set<String> names = new HashSet<>();
        if (name.isEmpty()) return names;
        names.add(name);
        if (name.length() >= 4) { // shorter fragments would match half the item list
            names.addAll(jdbc.sql("""
                    select distinct lower(trim(generic_name)) from inventory.item
                    where deleted_at is null and generic_name is not null and trim(generic_name) <> ''
                    and (strpos(lower(name), ?) > 0 or lower(generic_name) = ?)""").params(name, name).query(String.class).list());
        }
        return names;
    }
}
