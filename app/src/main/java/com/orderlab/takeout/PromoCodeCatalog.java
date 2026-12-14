package com.orderlab.takeout;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verified stackable promo code catalog: ONLY Meituan 11525 and Taobao Flash Sale 188906.
 * Supports both single-line and adjacent two-line coupon layouts (e.g. "¥7" + "满28可用").
 */
public final class PromoCodeCatalog {
    public static final String MEITUAN_STACK_CODE = "11525";
    public static final String TAOBAO_STACK_CODE = "188906";
    public static final String HEADER_TITLE = "叠加口令";
    public static final String HEADER_HINT = "美团 11525 · 淘宝闪购 188906（可叠加省钱）";

    private static final String NUM = "([0-9]{1,5}(?:\\.[0-9]{1,2})?)";
    private static final Pattern FULL_MINUS = Pattern.compile("满\\s*" + NUM + "\\s*(?:元)?\\s*(?:减|立减|抵|-)\\s*" + NUM + "\\s*(?:元)?");
    private static final Pattern COMPACT_COUPON = Pattern.compile("(?<![0-9.])([0-9]{2,3})\\s*-\\s*([0-9]{1,2}(?:\\.[0-9]{1,2})?)\\s*券");
    private static final Pattern STORE_RED_PACKET = Pattern.compile("(?<![0-9.])" + NUM + "\\s*元\\s*(?:店铺红包|店铺券|叠加红包|商家红包)");
    private static final Pattern AMOUNT_THEN_THRESHOLD = Pattern.compile("[¥￥]\\s*" + NUM + "\\s*(?:元)?\\s*(?:红包|神券|叠红包|券|立减)?\\s*满\\s*" + NUM + "\\s*(?:元)?(?:可用|使用|减)?");
    private static final Pattern STACK_DEDUCT = Pattern.compile("(?:店铺活动/券|叠红包|商家叠加券|组合红包|可减)\\s*[:：]?\\s*-?\\s*[¥￥]\\s*" + NUM);
    private static final Pattern NO_THRESHOLD = Pattern.compile("(?:无门槛|通用红包|现金红包|直减)\\s*[¥￥]?\\s*" + NUM + "\\s*(?:元)?|[¥￥]\\s*" + NUM + "\\s*(?:元)?\\s*(?:无门槛|通用)");
    private static final Pattern STANDALONE_YUAN = Pattern.compile("^[¥￥]\\s*" + NUM + "\\s*元?$");
    private static final Pattern THRESHOLD_ONLY = Pattern.compile("^满\\s*" + NUM + "\\s*元?(?:可用|使用)?$");

    private PromoCodeCatalog() { }

    public enum Category {
        MERCHANT_STACK_VOUCHER("叠加红包", true);

        public final String label;
        public final boolean defaultStackable;

        Category(String label, boolean defaultStackable) {
            this.label = label;
            this.defaultStackable = defaultStackable;
        }
    }

    public static final class ClaimedVoucher {
        public final long thresholdFen;
        public final long discountFen;
        public final boolean stackable;
        public final boolean verifiedOnScreen;
        public final long claimedAtMillis;
        public final String note;

        public ClaimedVoucher(long thresholdFen, long discountFen, boolean stackable,
                              boolean verifiedOnScreen, long claimedAtMillis, String note) {
            this.thresholdFen = Math.max(0L, thresholdFen);
            this.discountFen = Math.max(0L, discountFen);
            this.stackable = stackable;
            this.verifiedOnScreen = verifiedOnScreen;
            this.claimedAtMillis = claimedAtMillis;
            this.note = note == null ? "" : note;
        }

        public boolean appliesTo(long baseFen) {
            return discountFen > 0 && baseFen >= thresholdFen;
        }

        public String displayRule() {
            if (discountFen <= 0) return "未领券";
            String off = OrderAnalysis.money(discountFen);
            return thresholdFen <= 0 ? "叠减" + off : "满" + OrderAnalysis.money(thresholdFen) + "叠减" + off;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("thresholdFen", thresholdFen);
            map.put("discountFen", discountFen);
            map.put("stackable", stackable);
            map.put("verifiedOnScreen", verifiedOnScreen);
            map.put("claimedAtMillis", claimedAtMillis);
            map.put("note", note);
            return map;
        }

        public static ClaimedVoucher fromMap(Map<String, Object> map) {
            if (map == null || map.isEmpty()) return null;
            Long discount = SimpleJson.asLong(map.get("discountFen"));
            if (discount == null || discount <= 0) return null;
            Long threshold = SimpleJson.asLong(map.get("thresholdFen"));
            boolean stackable = SimpleJson.asBoolean(map.get("stackable"), true);
            boolean verified = SimpleJson.asBoolean(map.get("verifiedOnScreen"), false);
            Long claimedAt = SimpleJson.asLong(map.get("claimedAtMillis"));
            String note = SimpleJson.asString(map.get("note"), "");
            return new ClaimedVoucher(threshold == null ? 0L : threshold, discount, stackable,
                    verified, claimedAt == null ? 0L : claimedAt, note);
        }
    }

    public static final class PromoEntry {
        public final String platform; // OrderAnalysis.MEITUAN or OrderAnalysis.TAOBAO_ELEME
        public final String code;
        public final String title;
        public final Category category;
        public final boolean enabled;
        public final ClaimedVoucher claimedVoucher;

        public PromoEntry(String platform, String code, String title, Category category,
                          boolean enabled, ClaimedVoucher claimedVoucher) {
            this.platform = platform == null ? OrderAnalysis.UNKNOWN : platform;
            this.code = code == null ? "" : code.trim();
            this.title = title == null ? "" : title.trim();
            this.category = category == null ? Category.MERCHANT_STACK_VOUCHER : category;
            this.enabled = enabled;
            this.claimedVoucher = claimedVoucher;
        }

        public PromoEntry withEnabled(boolean nextEnabled) {
            return new PromoEntry(platform, code, title, category, nextEnabled, claimedVoucher);
        }

        public PromoEntry withVoucher(ClaimedVoucher voucher) {
            return new PromoEntry(platform, code, title, category, enabled, voucher);
        }

        public String targetPackage() {
            return OrderAnalysis.MEITUAN.equals(platform) ? "com.sankuai.meituan" : "com.taobao.taobao";
        }

        public String shortLabel() {
            return code + " " + title;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("platform", platform);
            map.put("code", code);
            map.put("title", title);
            map.put("category", category.name());
            map.put("enabled", enabled);
            if (claimedVoucher != null) map.put("claimedVoucher", claimedVoucher.toMap());
            return map;
        }

        public static PromoEntry fromMap(Map<String, Object> map) {
            if (map == null || map.isEmpty()) return null;
            String platform = SimpleJson.asString(map.get("platform"), "");
            String code = SimpleJson.asString(map.get("code"), "").trim();
            String title = SimpleJson.asString(map.get("title"), "").trim();
            if (platform.isEmpty() || code.isEmpty()) return null;
            boolean enabled = SimpleJson.asBoolean(map.get("enabled"), true);
            ClaimedVoucher voucher = ClaimedVoucher.fromMap(SimpleJson.asObject(map.get("claimedVoucher")));
            return new PromoEntry(platform, code, title, Category.MERCHANT_STACK_VOUCHER, enabled, voucher);
        }
    }

    /** Retains ONLY the 2 verified stackable secret codes: Meituan 11525 and Taobao Flash Sale 188906. */
    public static List<PromoEntry> defaultEntries() {
        List<PromoEntry> list = new ArrayList<>();
        list.add(new PromoEntry(OrderAnalysis.MEITUAN, MEITUAN_STACK_CODE, "甄选好店叠加券",
                Category.MERCHANT_STACK_VOUCHER, true, null));
        list.add(new PromoEntry(OrderAnalysis.TAOBAO_ELEME, TAOBAO_STACK_CODE, "闪购商家叠加券",
                Category.MERCHANT_STACK_VOUCHER, true, null));
        return Collections.unmodifiableList(list);
    }

    public static boolean isAllowedCode(String platform, String code) {
        return (OrderAnalysis.MEITUAN.equals(platform) && MEITUAN_STACK_CODE.equals(code))
                || (OrderAnalysis.TAOBAO_ELEME.equals(platform) && TAOBAO_STACK_CODE.equals(code));
    }

    public static List<PromoEntry> forPlatform(List<PromoEntry> entries, String platform) {
        if (entries == null || platform == null) return Collections.emptyList();
        List<PromoEntry> out = new ArrayList<>();
        for (PromoEntry entry : entries) {
            if (entry != null && platform.equals(entry.platform)) out.add(entry);
        }
        return out;
    }

    /**
     * Parses stackable voucher rules from real Meituan 11525 / Taobao 188906 screens,
     * including two-line split cards like "¥7" + "满28可用", "28-13券", and "7元店铺红包".
     */
    public static ClaimedVoucher parseVoucherFromScreen(List<String> rawLines, PromoEntry entry, long nowMillis) {
        return parseVoucherFromScreen(rawLines, entry, 0L, nowMillis);
    }

    public static ClaimedVoucher parseVoucherFromScreen(List<String> rawLines, PromoEntry entry,
                                                        long targetBaseFen, long nowMillis) {
        if (rawLines == null || rawLines.isEmpty() || entry == null) return null;
        List<String> cleanLines = new ArrayList<>();
        for (String raw : rawLines) {
            if (raw == null) continue;
            String clean = Normalizer.normalize(raw, Normalizer.Form.NFKC).replaceAll("\\s+", " ").trim();
            if (!clean.isEmpty() && clean.length() <= 140) cleanLines.add(clean);
        }

        List<String> candidates = new ArrayList<>(cleanLines);
        for (int i = 0; i + 1 < cleanLines.size(); i++) {
            String joined = cleanLines.get(i) + " " + cleanLines.get(i + 1);
            if (joined.length() <= 140) candidates.add(joined);
        }

        List<ClaimedVoucher> parsed = new ArrayList<>();
        for (String line : candidates) {
            if (OrderPageRules.isForbiddenPaymentAction(line)) continue;
            if (line.contains("超级吃货卡") || line.contains("购卡")) continue;

            ClaimedVoucher candidate = matchFullMinus(line, true, nowMillis);
            if (candidate == null) candidate = matchCompactCoupon(line, true, nowMillis);
            if (candidate == null) candidate = matchStoreRedPacket(line, nowMillis);
            if (candidate == null) candidate = matchAmountThenThreshold(line, true, nowMillis);
            if (candidate == null) candidate = matchStackDeduct(line, nowMillis);
            if (candidate == null) candidate = matchNoThreshold(line, true, nowMillis);
            if (candidate != null) parsed.add(candidate);
        }
        return pickBestVoucher(parsed, targetBaseFen);
    }

    /**
     * 2D positioned OCR parser for multi-column promo screens like Meituan 11525 (4 side-by-side cards:
     * ¥13/满28元可用, ¥15/满38元可用, ...) and Taobao 188906 (store-specific 7元店铺红包 / 组合红包 ¥14 满28元可用).
     */
    static ClaimedVoucher parseVoucherFromPositionedLabels(List<ReceiptRows.Label> rows, int viewportWidth,
                                                           PromoEntry entry, String targetMerchant,
                                                           long targetBaseFen, long nowMillis) {
        if (rows == null || rows.isEmpty() || entry == null || viewportWidth <= 0) return null;

        // If targetMerchant is visible on 188906, scope candidates to that store's vertical card band!
        List<ReceiptRows.Label> scoped = rows;
        String matchedStoreHeader = "";
        if (targetMerchant != null && !targetMerchant.isEmpty() && TAOBAO_STACK_CODE.equals(entry.code)) {
            ReceiptRows.Label storeRow = null;
            double bestSim = 0.0;
            for (ReceiptRows.Label r : rows) {
                if (r.top < viewportWidth * 0.25) continue;
                double sim = LivePriceQuoteParser.merchantSimilarity(targetMerchant, r.text);
                if (sim >= 0.55 && sim > bestSim) {
                    bestSim = sim;
                    storeRow = r;
                }
            }
            if (storeRow != null) {
                matchedStoreHeader = storeRow.text;
                int bandTop = Math.max(0, storeRow.top - 40);
                int bandBottom = storeRow.bottom + (int) (viewportWidth * 0.65);
                List<ReceiptRows.Label> band = new ArrayList<>();
                for (ReceiptRows.Label r : rows) {
                    if (r.top >= bandTop && r.top <= bandBottom) band.add(r);
                }
                if (!band.isEmpty()) scoped = band;
            }
        }

        List<ClaimedVoucher> found = new ArrayList<>();
        // 1. Pair vertically aligned "¥13" + "满28元可用" boxes (crucial for Meituan 11525's 4-column row and Taobao 188906's right card)
        for (ReceiptRows.Label amt : scoped) {
            String aText = Normalizer.normalize(amt.text, Normalizer.Form.NFKC).replaceAll("\\s+", " ").trim();
            Matcher am = STANDALONE_YUAN.matcher(aText);
            if (!am.matches()) continue;
            Long discount = toFen(am.group(1));
            if (discount == null || discount <= 0 || discount > 10_000L) continue;
            int amtCx = (amt.left + amt.right) / 2;
            for (ReceiptRows.Label thr : scoped) {
                if (thr == amt || thr.top < amt.top) continue;
                int dy = thr.top - amt.bottom;
                if (dy < -12 || dy > viewportWidth * 0.20) continue;
                int thrCx = (thr.left + thr.right) / 2;
                if (Math.abs(thrCx - amtCx) > viewportWidth * 0.16) continue;
                String tText = Normalizer.normalize(thr.text, Normalizer.Form.NFKC).replaceAll("\\s+", " ").trim();
                Matcher tm = THRESHOLD_ONLY.matcher(tText);
                if (!tm.matches()) continue;
                Long threshold = toFen(tm.group(1));
                if (saneVoucher(threshold, discount)) {
                    String note = (matchedStoreHeader.isEmpty() ? "" : matchedStoreHeader + " ") + aText + " " + tText;
                    found.add(new ClaimedVoucher(threshold, discount, true, true, nowMillis, note));
                }
            }
        }

        // 2. Also collect explicit single-line / store-red-packet vouchers from scoped rows
        List<String> lines = new ArrayList<>();
        for (ReceiptRows.Label r : scoped) lines.add(r.text);
        for (String raw : lines) {
            String clean = Normalizer.normalize(raw, Normalizer.Form.NFKC).replaceAll("\\s+", " ").trim();
            if (clean.isEmpty() || OrderPageRules.isForbiddenPaymentAction(clean)
                    || clean.contains("超级吃货卡") || clean.contains("购卡")) continue;
            ClaimedVoucher c = matchStoreRedPacket(clean, nowMillis);
            if (c != null) {
                String note = (matchedStoreHeader.isEmpty() ? "" : matchedStoreHeader + " ") + clean;
                // Prefer pure stackable store red packet on 188906 when store is matched!
                if (!matchedStoreHeader.isEmpty()) {
                    return new ClaimedVoucher(c.thresholdFen, c.discountFen, true, true, nowMillis, note);
                }
                found.add(new ClaimedVoucher(c.thresholdFen, c.discountFen, true, true, nowMillis, note));
                continue;
            }
            c = matchCompactCoupon(clean, true, nowMillis);
            if (c == null) c = matchFullMinus(clean, true, nowMillis);
            if (c == null) c = matchAmountThenThreshold(clean, true, nowMillis);
            if (c != null) found.add(c);
        }

        if (!found.isEmpty()) {
            return pickBestVoucher(found, targetBaseFen);
        }
        return parseVoucherFromScreen(lines, entry, targetBaseFen, nowMillis);
    }

    private static ClaimedVoucher pickBestVoucher(List<ClaimedVoucher> candidates, long targetBaseFen) {
        if (candidates == null || candidates.isEmpty()) return null;
        // When targetBaseFen > 0 (e.g. a ¥32 checkout), prefer the highest discount whose threshold <= targetBaseFen!
        ClaimedVoucher bestApplicable = null;
        ClaimedVoucher bestBroad = null;
        ClaimedVoucher bestFallback = null;
        for (ClaimedVoucher c : candidates) {
            if (targetBaseFen > 0 && c.appliesTo(targetBaseFen)) {
                if (bestApplicable == null
                        || c.discountFen > bestApplicable.discountFen
                        || (c.discountFen == bestApplicable.discountFen && c.thresholdFen > 0 && bestApplicable.thresholdFen == 0)) {
                    bestApplicable = c;
                }
            }
            if (targetBaseFen <= 0 && c.thresholdFen > 0 && c.thresholdFen <= 3000L) {
                if (bestBroad == null || c.discountFen > bestBroad.discountFen) {
                    bestBroad = c;
                }
            }
            if (bestFallback == null
                    || c.discountFen > bestFallback.discountFen
                    || (c.discountFen == bestFallback.discountFen && c.thresholdFen > 0 && bestFallback.thresholdFen == 0)) {
                bestFallback = c;
            }
        }
        if (bestApplicable != null) return bestApplicable;
        if (bestBroad != null) return bestBroad;
        return bestFallback;
    }

    private static ClaimedVoucher matchCompactCoupon(String line, boolean stackable, long nowMillis) {
        Matcher m = COMPACT_COUPON.matcher(line);
        if (!m.find()) return null;
        Long threshold = toFen(m.group(1));
        Long discount = toFen(m.group(2));
        if (!saneVoucher(threshold, discount)) return null;
        return new ClaimedVoucher(threshold, discount, stackable, true, nowMillis, line);
    }

    private static ClaimedVoucher matchStoreRedPacket(String line, long nowMillis) {
        Matcher m = STORE_RED_PACKET.matcher(line);
        if (!m.find()) return null;
        Long discount = toFen(m.group(1));
        if (!saneVoucher(0L, discount)) return null;
        return new ClaimedVoucher(0L, discount, true, true, nowMillis, line);
    }

    private static ClaimedVoucher matchFullMinus(String line, boolean stackable, long nowMillis) {
        Matcher m = FULL_MINUS.matcher(line);
        if (!m.find()) return null;
        Long threshold = toFen(m.group(1));
        Long discount = toFen(m.group(2));
        if (!saneVoucher(threshold, discount)) return null;
        return new ClaimedVoucher(threshold, discount, stackable, true, nowMillis, line);
    }

    private static ClaimedVoucher matchAmountThenThreshold(String line, boolean stackable, long nowMillis) {
        Matcher m = AMOUNT_THEN_THRESHOLD.matcher(line);
        if (!m.find()) return null;
        Long discount = toFen(m.group(1));
        Long threshold = toFen(m.group(2));
        if (!saneVoucher(threshold, discount)) return null;
        return new ClaimedVoucher(threshold, discount, stackable, true, nowMillis, line);
    }

    private static ClaimedVoucher matchStackDeduct(String line, long nowMillis) {
        Matcher m = STACK_DEDUCT.matcher(line);
        if (!m.find()) return null;
        Long discount = toFen(m.group(1));
        if (!saneVoucher(0L, discount)) return null;
        return new ClaimedVoucher(0L, discount, true, true, nowMillis, line);
    }

    private static ClaimedVoucher matchNoThreshold(String line, boolean stackable, long nowMillis) {
        Matcher m = NO_THRESHOLD.matcher(line);
        if (!m.find()) return null;
        String num = m.group(1) != null ? m.group(1) : m.group(2);
        Long discount = toFen(num);
        if (!saneVoucher(0L, discount)) return null;
        return new ClaimedVoucher(0L, discount, stackable, true, nowMillis, line);
    }

    private static boolean saneVoucher(Long thresholdFen, Long discountFen) {
        if (thresholdFen == null || discountFen == null) return false;
        if (discountFen <= 0 || discountFen > 10_000L) return false;
        if (thresholdFen > 0 && discountFen > thresholdFen) return false;
        return true;
    }

    private static Long toFen(String number) {
        try {
            return new BigDecimal(number).movePointRight(2).longValueExact();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
