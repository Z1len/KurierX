package cz.courierledger.portal;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Extract only explicitly labelled scalar values. Never return arbitrary OCR text. */
public final class PortalFields {
    private PortalFields() {}

    private static final String ORDERS = "(?:pocet )?(?:dorucenych objednavek|dorucene objednavky|objednavky|objednavek)";
    private static final String MONTH = "(?:(?:za|v) )?(?:(?:tento|tomto|aktualni|aktualnim) )?mesic(?:i)?";
    private static final String RU_ORDERS = "(?:количество заказов|заказов|заказы)";
    private static final String RU_MONTH = "(?:за |в )?(?:этот |этом |текущий |текущем )?месяц(?:е)?";
    private static final String EN_ORDERS = "(?:delivered )?orders";

    private enum Field {
        RATING("rating", "Рейтинг",
            "(?:moje |prumerne |zakaznicke )?hodnoceni(?: kuryra| zakazniku)?|(?:my |average |driver )?rating|(?:мой |средний )?рейтинг(?: курьера)?"),
        KARMA("karma", "Карма", "(?:prubezna |moje |tvoje |aktualni |my |kuryrni )?karma(?: kuryra| body)?|(?:stav|hodnota|pocet bodu) karmy|(?:моя )?карма"),
        DELAY("delay", "Опоздания", "zpozdeni|zpozdene objednavky|delays?|late deliveries|опоздания"),
        MONTHLY("orders_month", "Заказы за месяц",
            ORDERS + " " + MONTH + "|" + MONTH + " " + ORDERS
            + "|(?:this month|monthly) " + EN_ORDERS + "|" + EN_ORDERS + " (?:this month|for the month)"
            + "|" + RU_ORDERS + " " + RU_MONTH + "|" + RU_MONTH + " " + RU_ORDERS),
        ALL("orders_total", "Всего заказов",
            "(?:celkem |celkovy )" + ORDERS + "|" + ORDERS + " (?:celkem|celkove|za celou dobu)"
            + "|total " + EN_ORDERS + "|" + EN_ORDERS + " (?:total|all time)"
            + "|(?:всего |общее )" + RU_ORDERS + "|" + RU_ORDERS + " (?:всего|за всё время|за все время)"),
        PENALTIES("penalties", "Штрафы",
            "(?:(?:celkove |mesicni )?(?:pokuty|penalizace|sankce|penale)|pokuta"
            + "|(?:soucet|celkova vyse) (?:pokut|penalizaci|sankci))(?: " + MONTH + ")?|penalties|fines|штрафы"),
        BONUSES("bonuses", "Бонусы",
            "(?:(?:celkove |mesicni )?(?:bonusy|odmeny|premie)|bonus|odmena"
            + "|(?:soucet|celkova vyse) (?:bonusu|odmen|premii))(?: " + MONTH + ")?|bonuses|бонусы"),
        EARNINGS("earnings", "Заработок", "vydelek|vydelky|vyplata|celkovy vydelek|earnings|pay|заработок|доход"),
        TIPS("tips", "Чаевые", "(?:(?:celkove |mesicni )?spropitne|dyska|dysko|soucet spropitneho)(?: " + MONTH + ")?|tips|чаевые"),
        BLOCKS("blocks", "Блоки заказов", "zakazkove bloky"),
        SHIFTS("shifts", "Количество смен",
            "(?:pocet (?:(?:odpracovanych|odjetych|dokoncenych) )?(?:smen|bloku)"
            + "|(?:(?:odpracovane|odjete|dokoncene) )?(?:smeny|bloky))(?: celkem| " + MONTH + ")?"
            + "|(?:completed )?shifts|смены|количество смен|отработано смен"),
        TIME("shift_time", "Время смены",
            "(?:(?:dnesni|pristi|dalsi) )?(?:smena|blok)|cas (?:smeny|bloku)|(?:next )?shift(?: time)?|(?:следующая |время )?смен[аы]");

        final String key;
        final String title;
        final Pattern labels;

        Field(String key, String title, String regex) {
            this.key = key;
            this.title = title;
            boolean financial = "penalties".equals(key) || "bonuses".equals(key) || "earnings".equals(key) || "tips".equals(key);
            labels = Pattern.compile(financial ? "(?:total |celkem |всего )?(?:" + regex + ")(?: celkem| total| всего)?" : regex);
        }
    }

    private static final Pattern DIACRITICS = Pattern.compile("(?<=[a-z])\\p{M}+");
    private static final Pattern SPACE = Pattern.compile("[\\p{Z}\\s]+");
    private static final Pattern END_LABEL = Pattern.compile(" ?[:=|]$");
    private static final Pattern ROW = Pattern.compile("([a-zа-яё .]+?) ?(?:[:=|] ?)?([+-]? ?[0-9].*)?");
    private static final Pattern NUMBER = Pattern.compile("([+-]? ?[0-9].*)");
    private static final Pattern CURRENCY = Pattern.compile("kc|czk");
    private static final String INTEGER = "(?:[0-9]{1,8}|[0-9]{1,3}(?: [0-9]{3}){1,2})";
    // A dot is a thousands separator only with an explicit Czech decimal comma.
    // Keep an ambiguous 1.250 Kč invalid. The Czech suffix ",-" means zero hellers.
    private static final Pattern MONEY = Pattern.compile("([+-]? ?(?:" + INTEGER + "(?:[,.] ?[0-9]{1,2}|, ?-)?"
        + "|[0-9]{1,3}(?:[.][0-9]{3}){1,2},(?:[0-9]{1,2}|-))) ?(?:kc|czk)");
    private static final Pattern ORDER_COUNT = Pattern.compile("(" + INTEGER + ")(?: objednavek| orders| заказов)?");
    private static final Pattern SHIFT_COUNT = Pattern.compile("([0-9]{1,5})(?: smen[ay]?| blok[yu]?| shifts| смен)?");
    private static final Pattern BLOCK_COUNTS = Pattern.compile("([0-9]{1,5}) ?/ ?([0-9]{1,5})");
    private static final Pattern SCORE = Pattern.compile("([+-]? ?[0-9]{1,5}(?:[,.] ?[0-9]{1,2})?)(?: ?(%|/ ?(?:5|10)|bod[yu]?|points|баллов))?");
    private static final String CLOCK = "([01]?[0-9]|2[0-3]):([0-5][0-9])";
    private static final Pattern RANGE = Pattern.compile(CLOCK + " ?- ?" + CLOCK);

    public static String label(String key) {
        for (Field field : Field.values()) if (field.key.equals(key)) return field.title;
        return "";
    }

    private static String normalize(String text) {
        if (text == null || text.length() > 160) return "";
        String line = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        line = DIACRITICS.matcher(line).replaceAll("").replace('−', '-').replace('–', '-').replace('—', '-');
        return SPACE.matcher(Normalizer.normalize(line, Normalizer.Form.NFC)).replaceAll(" ").trim();
    }

    /** Exact label lookup, also for callers pairing OCR boxes by position. */
    public static String keyOf(String label) {
        String name = END_LABEL.matcher(normalize(label)).replaceAll("");
        for (Field field : Field.values()) if (field.labels.matcher(name).matches()) return field.key;
        return null;
    }

    /** Validate a single value without trusting its surroundings or guessing a currency. */
    public static String valueOf(String key, String rawValue) {
        for (Field field : Field.values()) if (field.key.equals(key)) return value(field, normalize(rawValue));
        return null;
    }

    static boolean currencyOnly(String text) {
        return CURRENCY.matcher(normalize(text)).matches();
    }

    static boolean signOnly(String text) {
        String s = normalize(text);
        return "+".equals(s) || "-".equals(s);
    }

    public static Map<String, String> parse(String text) {
        Map<String, String> result = new LinkedHashMap<>();
        if (text == null || text.isEmpty() || text.length() > 32768) return result;
        String[] lines = text.split("\\r\\n?|\\n");
        for (int i = 0; i < lines.length; i++) lines[i] = normalize(lines[i]);
        Set<String> conflicts = new HashSet<>();
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].isEmpty()) continue;
            // Accept at most one label wrap, then a value on this or the immediately following line.
            for (int j = i; j < lines.length && j <= i + 1; j++) {
                Matcher row = ROW.matcher(i == j ? lines[i] : lines[i] + " " + lines[j]);
                if (!row.matches()) break;
                String key = keyOf(row.group(1));
                String raw = row.group(2);
                if (key == null && raw == null) continue;
                if (key == null) break;
                int end = j;
                if (raw == null && j + 1 < lines.length && NUMBER.matcher(lines[j + 1]).matches()) {
                    raw = lines[++end];
                }
                if (raw == null) continue;
                if (end + 1 < lines.length && CURRENCY.matcher(lines[end + 1]).matches()) raw += " " + lines[++end];
                String value = valueOf(key, raw);
                if (value != null && !conflicts.contains(key)) {
                    String prior = result.put(key, value);
                    if (prior != null && !prior.equals(value)) {
                        result.remove(key);
                        conflicts.add(key);
                    }
                }
                i = end;
                break;
            }
        }
        return result;
    }

    private static String value(Field field, String raw) {
        Matcher m;
        switch (field) {
            case ALL:
            case MONTHLY:
            case SHIFTS:
                m = (field == Field.SHIFTS ? SHIFT_COUNT : ORDER_COUNT).matcher(raw);
                return m.matches() ? decimal(m.group(1)) : null;
            case BLOCKS:
                m = BLOCK_COUNTS.matcher(raw);
                return m.matches() ? m.group(1) + " / " + m.group(2) : null;
            case TIME:
                m = RANGE.matcher(raw);
                return m.matches() ? hour(m.group(1)) + ":" + m.group(2) + "–" + hour(m.group(3)) + ":" + m.group(4) : null;
            case DELAY:
            case KARMA:
            case RATING:
                m = SCORE.matcher(raw);
                if (!m.matches()) return null;
                String number = decimal(m.group(1));
                String unit = m.group(2) == null ? "" : m.group(2).replace(" ", "");
                double score = Double.parseDouble(number.replace(',', '.'));
                if (field == Field.RATING && score < 0) return null;
                if ("%".equals(unit)) return score >= 0 && score <= 100 ? number + " %" : null;
                if (field == Field.DELAY) return null;
                if (unit.startsWith("/")) return score <= Integer.parseInt(unit.substring(1)) && score >= 0 ? number + unit : null;
                if (field == Field.RATING && (score > 5 || !unit.isEmpty())) return null;
                return number;
            default:
                m = MONEY.matcher(raw);
                if (!m.matches()) return null;
                String amount = m.group(1).replace(" ", "");
                if (amount.contains(",")) amount = amount.replace(".", "").replace(",-", "");
                return decimal(amount) + " Kč";
        }
    }

    private static String decimal(String number) {
        return new BigDecimal(number.replace(" ", "").replace(',', '.')).stripTrailingZeros()
            .toPlainString().replace('.', ',');
    }

    private static String hour(String text) {
        return text.length() == 1 ? "0" + text : text;
    }
}
