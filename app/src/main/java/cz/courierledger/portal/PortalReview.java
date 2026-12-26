package cz.courierledger.portal;

import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable readings for a local review, separated from the payroll ledger. */
public final class PortalReview {
    private PortalReview() {}

    public static final class Reading {
        public final String value;
        public final long at;
        public final boolean changed;
        public Reading(String value, long at, boolean changed) {
            this.value = value;
            this.at = at;
            this.changed = changed;
        }
    }

    public static Map<String,Reading> observe(Map<String,Reading> before,
                                               Map<String,String> incoming, long at) {
        Map<String,Reading> next = new LinkedHashMap<>(before);
        for (Map.Entry<String,String> item : incoming.entrySet()) {
            String key = item.getKey();
            String number = PortalFields.valueOf(key, item.getValue());
            if (number == null) continue;
            Reading old = before.get(key);
            boolean changed = old != null && (old.changed || !old.value.equals(number));
            next.put(key, new Reading(number, at, changed));
        }
        // Impossible order counts must be reviewed before either can be checked.
        Reading month = next.get("orders_month"), total = next.get("orders_total");
        if (month != null && total != null && Long.parseLong(month.value) > Long.parseLong(total.value)) {
            next.put("orders_month",new Reading(month.value,month.at,true));
            next.put("orders_total",new Reading(total.value,total.at,true));
        }
        return next;
    }

    public static Map<String,Reading> merge(Map<String,Reading> saved, Map<String,Reading> draft,
                                            java.util.Set<String> accepted) {
        Map<String,Reading> result = new LinkedHashMap<>(saved);
        for (String key : accepted) {
            Reading r = draft.get(key);
            if (r != null && PortalFields.valueOf(key, r.value) != null)
                result.put(key, new Reading(r.value, r.at, false));
        }
        return result;
    }
}
