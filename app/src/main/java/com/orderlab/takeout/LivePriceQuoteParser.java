package com.orderlab.takeout;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses live store/cart/checkout screen labels from Meituan and Taobao Flash Sale into structured quotes,
 * and provides conservative cross-platform merchant/dish matching.
 */
public final class LivePriceQuoteParser {
    private static final String NUM = "([0-9]{1,6}(?:\\.[0-9]{1,2})?)(?![.0-9])";
    private static final Pattern PAYABLE = Pattern.compile("(?:合计|应付|实付|实付款|预估到手|预估实付|到手价|小计|总计|共需支付|待支付|去结算|提交订单|立即支付)\\s*[:：]?\\s*(?:已优惠\\s*[¥￥]?\\s*[0-9.]+\\s*)?[¥￥]?\\s*" + NUM);
    private static final Pattern DISCOUNTED_AFTER = Pattern.compile("(?:优惠后|到手价|神券价)\\s*[:：]?\\s*[¥￥]\\s*" + NUM);
    private static final Pattern PRICE_BEFORE_COUPON_TAG = Pattern.compile("[¥￥]\\s*" + NUM + "\\s*(?:神券价|到手价|预估到手|优惠后)");
    private static final Pattern PRICE_BEFORE_DISCOUNT_TAG = Pattern.compile("[¥￥]\\s*" + NUM + "\\s*(?:折后价|会员价|秒杀价)");
    private static final Pattern MEITUAN_BOTTOM_TOTAL = Pattern.compile("^[¥￥]\\s*" + NUM + "\\s*共减\\s*[¥￥]?\\s*[0-9.]+");
    private static final Pattern DELIVERY = Pattern.compile("(?:用户配送费|预估配送费|配送费|配送费用|运费)\\s*[:：]?\\s*[¥￥]?\\s*" + NUM);
    private static final Pattern PACKING = Pattern.compile("(?:打包费|包装费|餐盒费)\\s*[:：]?\\s*[¥￥]?\\s*" + NUM);
    private static final Pattern DISCOUNT = Pattern.compile("(?:已优惠|共优惠|总优惠|共减|已省|已减|优惠合计|红包抵扣|神券抵扣|满减优惠|店铺活动/券|闪购红包|美团红包)\\s*[:：]?\\s*-?\\s*[¥￥]?\\s*" + NUM);
    private static final Pattern STORE_COUPON_APPLIED = Pattern.compile("(?:店铺活动/券|商家代金券|店铺红包)\\s*[:：]?\\s*-\\s*[¥￥]\\s*" + NUM);
    private static final Pattern MONEY = Pattern.compile("[¥￥]\\s*" + NUM + "|" + NUM + "\\s*元");
    private static final Pattern LEADING_MONEY_PAIR = Pattern.compile("^[¥￥]\\s*" + NUM + "(?:\\s+[¥￥]?\\s*" + NUM + "|\\s*[¥￥]\\s*" + NUM + ")?");

    private LivePriceQuoteParser() { }

    public enum QuoteKind {
        CHECKOUT_FINAL("实测结算价"),
        STORE_LISTED("店铺实测价"),
        HISTORICAL_CROSS_PLATFORM("历史同菜实付"),
        ESTIMATED_WITH_PROMO("密令重算预估");

        public final String label;
        QuoteKind(String label) { this.label = label; }
    }

    public static final class PlatformQuote {
        public final String id;
        public final String platform; // OrderAnalysis.MEITUAN or OrderAnalysis.TAOBAO_ELEME
        public final String merchant;
        public final String dishName;
        public final String dishImagePath;
        public final QuoteKind kind;
        public final Long itemSubtotalFen;
        public final Long deliveryFeeFen;
        public final Long packingFeeFen;
        public final Long platformDiscountFen;
        public final Long finalTotalFen;
        public final Long optimizedTotalFen;
        public final String extraOffersSummary;
        public final List<String> checkoutLines;
        public final List<String> appliedPromoCodes;
        public final long capturedAtMillis;
        public final String sourceNote;

        public PlatformQuote(String id, String platform, String merchant, String dishName, String dishImagePath,
                             QuoteKind kind, Long itemSubtotalFen, Long deliveryFeeFen, Long packingFeeFen,
                             Long platformDiscountFen, Long finalTotalFen, List<String> appliedPromoCodes,
                             long capturedAtMillis, String sourceNote) {
            this(id, platform, merchant, dishName, dishImagePath, kind, itemSubtotalFen, deliveryFeeFen,
                    packingFeeFen, platformDiscountFen, finalTotalFen, null, "", Collections.emptyList(),
                    appliedPromoCodes, capturedAtMillis, sourceNote);
        }

        public PlatformQuote(String id, String platform, String merchant, String dishName, String dishImagePath,
                             QuoteKind kind, Long itemSubtotalFen, Long deliveryFeeFen, Long packingFeeFen,
                             Long platformDiscountFen, Long finalTotalFen, Long optimizedTotalFen,
                             String extraOffersSummary, List<String> checkoutLines, List<String> appliedPromoCodes,
                             long capturedAtMillis, String sourceNote) {
            this.id = id == null ? "" : id;
            this.platform = platform == null ? OrderAnalysis.UNKNOWN : platform;
            this.merchant = merchant == null ? "" : merchant.trim();
            this.dishName = dishName == null ? "" : dishName.trim();
            this.dishImagePath = dishImagePath == null ? "" : dishImagePath.trim();
            this.kind = kind == null ? QuoteKind.STORE_LISTED : kind;
            this.itemSubtotalFen = itemSubtotalFen;
            this.deliveryFeeFen = deliveryFeeFen;
            this.packingFeeFen = packingFeeFen;
            this.platformDiscountFen = platformDiscountFen;
            this.finalTotalFen = finalTotalFen;
            this.optimizedTotalFen = optimizedTotalFen;
            this.extraOffersSummary = extraOffersSummary == null ? "" : extraOffersSummary.trim();
            this.checkoutLines = checkoutLines == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(checkoutLines));
            this.appliedPromoCodes = appliedPromoCodes == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(appliedPromoCodes));
            this.capturedAtMillis = capturedAtMillis;
            this.sourceNote = sourceNote == null ? "" : sourceNote;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", id);
            map.put("platform", platform);
            map.put("merchant", merchant);
            map.put("dishName", dishName);
            map.put("dishImagePath", dishImagePath);
            map.put("kind", kind.name());
            if (itemSubtotalFen != null) map.put("itemSubtotalFen", itemSubtotalFen);
            if (deliveryFeeFen != null) map.put("deliveryFeeFen", deliveryFeeFen);
            if (packingFeeFen != null) map.put("packingFeeFen", packingFeeFen);
            if (platformDiscountFen != null) map.put("platformDiscountFen", platformDiscountFen);
            if (finalTotalFen != null) map.put("finalTotalFen", finalTotalFen);
            if (optimizedTotalFen != null) map.put("optimizedTotalFen", optimizedTotalFen);
            if (!extraOffersSummary.isEmpty()) map.put("extraOffersSummary", extraOffersSummary);
            if (!checkoutLines.isEmpty()) map.put("checkoutLines", checkoutLines);
            map.put("appliedPromoCodes", appliedPromoCodes);
            map.put("capturedAtMillis", capturedAtMillis);
            map.put("sourceNote", sourceNote);
            return map;
        }

        public static PlatformQuote fromMap(Map<String, Object> map) {
            if (map == null || map.isEmpty()) return null;
            String platform = SimpleJson.asString(map.get("platform"), "");
            if (platform.isEmpty()) return null;
            QuoteKind kind = QuoteKind.STORE_LISTED;
            try {
                kind = QuoteKind.valueOf(SimpleJson.asString(map.get("kind"), kind.name()));
            } catch (IllegalArgumentException ignored) { }
            List<String> codes = new ArrayList<>();
            for (Object item : SimpleJson.asList(map.get("appliedPromoCodes"))) {
                String code = SimpleJson.asString(item, "").trim();
                if (!code.isEmpty()) codes.add(code);
            }
            List<String> lines = new ArrayList<>();
            for (Object item : SimpleJson.asList(map.get("checkoutLines"))) {
                String line = SimpleJson.asString(item, "").trim();
                if (!line.isEmpty()) lines.add(line);
            }
            return new PlatformQuote(
                    SimpleJson.asString(map.get("id"), ""),
                    platform,
                    SimpleJson.asString(map.get("merchant"), ""),
                    SimpleJson.asString(map.get("dishName"), ""),
                    SimpleJson.asString(map.get("dishImagePath"), ""),
                    kind,
                    SimpleJson.asLong(map.get("itemSubtotalFen")),
                    SimpleJson.asLong(map.get("deliveryFeeFen")),
                    SimpleJson.asLong(map.get("packingFeeFen")),
                    SimpleJson.asLong(map.get("platformDiscountFen")),
                    SimpleJson.asLong(map.get("finalTotalFen")),
                    SimpleJson.asLong(map.get("optimizedTotalFen")),
                    SimpleJson.asString(map.get("extraOffersSummary"), ""),
                    lines,
                    codes,
                    SimpleJson.asLong(map.get("capturedAtMillis")) == null ? 0L : SimpleJson.asLong(map.get("capturedAtMillis")),
                    SimpleJson.asString(map.get("sourceNote"), ""));
        }
    }

    /**
     * 2D positioned parser for real Meituan / Taobao multi-column search-result & store cards
     * (e.g., store header "老地方烧烤(横琴长隆店)" with 4 side-by-side dish tiles where "香辣钉螺"
     * has "¥15 ¥32" directly below it in the same column).
     */
    static PlatformQuote parsePositionedSearchOrStore(String platform, String targetMerchant, String targetDish,
                                                      List<ReceiptRows.Label> rows, int viewportWidth,
                                                      List<String> claimedCodes, String dishImagePath, long nowMillis) {
        if (rows == null || rows.isEmpty() || viewportWidth <= 0) return null;
        if ((targetMerchant == null || targetMerchant.isEmpty()) && (targetDish == null || targetDish.isEmpty())) return null;

        // 1. Locate the matching store header card band (skipping top search bar & filter bar at top < 0.30*width)
        ReceiptRows.Label storeHeader = null;
        double bestStoreScore = 0.0;
        if (targetMerchant != null && !targetMerchant.isEmpty()) {
            for (ReceiptRows.Label r : rows) {
                if (r.top < viewportWidth * 0.30) continue;
                String clean = normalize(r.text);
                if (clean.contains("搜索结果") || clean.contains("仍然搜索") || clean.contains("也喜欢")
                        || clean.contains("相似") || clean.contains("为您推荐")) continue;
                double sim = merchantSimilarity(targetMerchant, clean);
                if (sim < 0.50) continue;
                // Prefer actual store titles (e.g. ending with "(xx店)") over query echoes containing the dish name
                double bonus = clean.matches(".*[（(][^）)]{1,14}店[)）]$") ? 0.12 : 0.0;
                double score = sim + bonus;
                if (score > bestStoreScore) {
                    bestStoreScore = score;
                    storeHeader = r;
                }
            }
        }
        int bandTop = storeHeader != null ? Math.max(0, storeHeader.top - 30) : (int) (viewportWidth * 0.30);
        int bandBottom = storeHeader != null ? storeHeader.bottom + (int) (viewportWidth * 0.85) : Integer.MAX_VALUE;
        if (storeHeader != null) {
            // Stop band before the next distinct store card if another store header appears below
            for (ReceiptRows.Label r : rows) {
                if (r.top <= storeHeader.bottom + viewportWidth * 0.25) continue;
                String c = normalize(r.text);
                if (c.matches(".*[（(][^）)]{1,14}店[)）]$") && merchantSimilarity(targetMerchant, c) < 0.45) {
                    bandBottom = Math.min(bandBottom, r.top - 10);
                }
            }
        }

        // 2. Check delivery fee in this store's band
        Long delivery = null;
        for (ReceiptRows.Label r : rows) {
            if (r.top < bandTop || r.top > bandBottom) continue;
            String c = normalize(r.text);
            if (c.contains("免配送费")) { delivery = 0L; break; }
            Matcher dm = DELIVERY.matcher(c);
            if (dm.find() && delivery == null) delivery = toFen(dm.group(1));
        }

        // 3. Find the best matching dish label inside the store card band, and look directly below (or right) for its price!
        if (targetDish != null && !targetDish.isEmpty()) {
            ReceiptRows.Label bestDishRow = null;
            double bestDishSim = 0.0;
            for (ReceiptRows.Label r : rows) {
                if (r.top < bandTop || r.top > bandBottom) continue;
                String c = normalize(r.text);
                if (c.matches(".*[¥￥].*") || c.contains("搜索结果")) continue;
                double sim = dishSimilarity(targetDish, c);
                if (sim >= 0.45 && sim > bestDishSim) {
                    bestDishSim = sim;
                    bestDishRow = r;
                }
            }
            if (bestDishRow != null) {
                int dishCx = (bestDishRow.left + bestDishRow.right) / 2;
                Long firstPrice = null;
                Long strikePrice = null;
                boolean taggedCoupon = false;
                int bestDist = Integer.MAX_VALUE;
                for (ReceiptRows.Label p : rows) {
                    if (p == bestDishRow || p.top < bandTop || p.top > bandBottom) continue;
                    String pc = normalize(p.text);
                    Matcher mp = LEADING_MONEY_PAIR.matcher(pc);
                    if (!mp.find()) continue;
                    Long val1 = toFen(mp.group(1));
                    if (val1 == null || val1 <= 0 || val1 > 50_000L) continue;
                    Long val2 = mp.group(2) != null ? toFen(mp.group(2)) : null;

                    int pCx = (p.left + p.right) / 2;
                    boolean belowSameCol = p.top >= bestDishRow.bottom - 12
                            && p.top - bestDishRow.bottom <= viewportWidth * 0.18
                            && Math.abs(pCx - dishCx) <= viewportWidth * 0.16;
                    boolean rightSameRow = p.left >= bestDishRow.right - 16
                            && Math.abs((p.top + p.bottom) / 2 - (bestDishRow.top + bestDishRow.bottom) / 2) <= viewportWidth * 0.08;
                    if (!belowSameCol && !rightSameRow) continue;

                    int dist = Math.abs(pCx - dishCx) + Math.abs(p.top - bestDishRow.bottom);
                    if (dist < bestDist) {
                        bestDist = dist;
                        firstPrice = val1;
                        strikePrice = val2;
                        taggedCoupon = pc.contains("神券") || pc.contains("到手") || pc.contains("优惠后")
                                || (val2 != null && val2 > val1);
                    }
                }
                if (firstPrice != null) {
                    long total = firstPrice + (delivery == null ? 0L : delivery);
                    QuoteKind kind = taggedCoupon ? QuoteKind.CHECKOUT_FINAL : QuoteKind.STORE_LISTED;
                    String storeName = storeHeader != null ? normalize(storeHeader.text) : targetMerchant;
                    String note = taggedCoupon
                            ? platform + "同店同菜实测优惠价" + (strikePrice != null ? "（原价" + OrderAnalysis.money(strikePrice) + "）" : "")
                            : platform + "同店同菜门店实测价";
                    return new PlatformQuote(
                            "live-" + platform + "-" + nowMillis,
                            platform,
                            storeName,
                            normalize(bestDishRow.text),
                            dishImagePath,
                            kind,
                            strikePrice != null && strikePrice > firstPrice ? strikePrice : firstPrice,
                            delivery,
                            null,
                            strikePrice != null && strikePrice > firstPrice ? (strikePrice - firstPrice) : null,
                            total,
                            claimedCodes,
                            nowMillis,
                            note);
                }
            }
        }
        return null;
    }

    /**
     * Parses a live Meituan or Taobao checkout/store/cart screen into a PlatformQuote for the target merchant & dish.
     */
    public static PlatformQuote parseScreen(String platform, String targetMerchant, String targetDish,
                                            List<String> rawLines, List<String> positionedFields,
                                            List<String> claimedCodes, String dishImagePath, long nowMillis) {
        if (rawLines == null || rawLines.isEmpty()) return null;
        List<String> lines = sanitize(rawLines);
        boolean checkout = OrderPageRules.isCheckoutPreviewScreen(lines);
        boolean store = OrderPageRules.isStoreOrDishScreen(lines) || (!checkout && hasInStoreDishCue(lines, targetDish));
        boolean searchCard = !checkout && !store && hasSearchResultCardCue(lines, targetMerchant, targetDish);
        if (!checkout && !store && !searchCard) return null;

        Long delivery = null, packing = null, discount = null, payable = null, dishPrice = null;
        boolean dishPriceIsCoupon = false;
        boolean hasStoreCouponOnCheckout = false;
        String matchedDish = "";
        double bestDishScore = 0.0;

        // 1. Check positioned fields first when available
        if (positionedFields != null) {
            for (String field : positionedFields) {
                String clean = normalize(field);
                if (clean.startsWith("配送费:")) delivery = firstFen(clean);
                else if (clean.startsWith("打包费:") || clean.startsWith("包装费:")) packing = firstFen(clean);
                else if (clean.startsWith("订单实付:")) payable = firstFen(clean);
                else if (clean.startsWith("菜名:")) {
                    Matcher paid = Pattern.compile("(?:单品实付|明细价):\\s*([0-9]+\\.[0-9]{2})").matcher(clean);
                    int qtyIdx = clean.indexOf("数量:");
                    String name = qtyIdx > 3 ? clean.substring(3, qtyIdx).trim() : clean.substring(3).trim();
                    double score = dishSimilarity(targetDish, name);
                    if (paid.find() && score >= bestDishScore && score >= 0.30) {
                        bestDishScore = score;
                        matchedDish = name;
                        dishPrice = toFen(paid.group(1));
                    }
                }
            }
        }

        // 2. Parse raw screen labels for checkout totals, fees, discounts, and adjacent dish prices
        Long mealTotal = null;
        Long payButtonTotal = null;
        Long discountedDishTotal = null;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            // Meituan bottom checkout bar: "¥24.9 共减¥21.8" or ["¥24.9", "共减¥21.8"]
            Matcher mtBottom = MEITUAN_BOTTOM_TOTAL.matcher(line);
            if (mtBottom.find()) {
                Long candidate = toFen(mtBottom.group(1));
                if (candidate != null && candidate > 0) mealTotal = candidate;
            } else if (i + 1 < lines.size() && lines.get(i + 1).startsWith("共减")) {
                Long val = standaloneFen(line);
                if (val != null && val > 0) mealTotal = val;
            }

            Matcher after = DISCOUNTED_AFTER.matcher(line);
            if (after.find()) {
                Long candidate = toFen(after.group(1));
                if (candidate != null && candidate > 0) discountedDishTotal = candidate;
            } else {
                Matcher beforeCoupon = PRICE_BEFORE_COUPON_TAG.matcher(line);
                if (beforeCoupon.find()) {
                    Long candidate = toFen(beforeCoupon.group(1));
                    if (candidate != null && candidate > 0) discountedDishTotal = candidate;
                }
            }

            Matcher storeCoupon = STORE_COUPON_APPLIED.matcher(line);
            if (storeCoupon.find()) {
                Long sc = toFen(storeCoupon.group(1));
                if (sc != null && sc >= 200L) hasStoreCouponOnCheckout = true;
            } else if ((line.equals("店铺活动/券") || line.startsWith("商家代金券")) && i + 1 < lines.size()) {
                Matcher nextSc = Pattern.compile("^-\\s*[¥￥]\\s*" + NUM).matcher(lines.get(i + 1));
                if (nextSc.find()) {
                    Long sc = toFen(nextSc.group(1));
                    if (sc != null && sc >= 200L) hasStoreCouponOnCheckout = true;
                }
            }

            Matcher p = PAYABLE.matcher(line);
            if (p.find()) {
                Long candidate = toFen(p.group(1));
                if (candidate != null && candidate > 0) {
                    if (line.contains("立即支付") || line.contains("提交订单")) payButtonTotal = candidate;
                    else if (line.contains("合计") && !line.contains("吃货卡")) mealTotal = candidate;
                    else payable = candidate;
                }
            } else if ((line.equals("合计") || line.equals("应付") || line.equals("实付") || line.equals("预估到手"))
                    && i + 1 < lines.size()) {
                for (int k = i + 1; k <= Math.min(lines.size() - 1, i + 4); k++) {
                    String nextLine = lines.get(k);
                    if (nextLine.equals("?") || nextLine.equals("？") || nextLine.equals("已优惠") || nextLine.equals("共减")) continue;
                    if (nextLine.startsWith("已优惠") || nextLine.startsWith("共减")) {
                        Matcher tailMoney = Pattern.compile("已优惠\\s*[¥￥]?\\s*[0-9.]+\\s*[¥￥]\\s*" + NUM).matcher(nextLine);
                        if (tailMoney.find()) {
                            Long tailVal = toFen(tailMoney.group(1));
                            if (tailVal != null && tailVal > 0) { mealTotal = tailVal; break; }
                        }
                        continue;
                    }
                    if ((nextLine.equals("¥") || nextLine.equals("￥")) && k + 1 < lines.size()) {
                        Long nextVal = toFen(lines.get(k + 1));
                        if (nextVal != null && nextVal > 0) { mealTotal = nextVal; break; }
                    }
                    Long nextVal = standaloneFen(nextLine);
                    if (nextVal != null && nextVal > 0) { mealTotal = nextVal; break; }
                }
            }

            if (line.contains("免配送费") && delivery == null) delivery = 0L;
            Matcher d = DELIVERY.matcher(line);
            if (d.find() && delivery == null) delivery = toFen(d.group(1));
            else if (line.matches("配送费|预估配送费|用户配送费|运费") && i + 1 < lines.size() && delivery == null) {
                delivery = lines.get(i + 1).contains("免配送费") ? 0L : standaloneFen(lines.get(i + 1));
            }

            Matcher pk = PACKING.matcher(line);
            if (pk.find() && packing == null) packing = toFen(pk.group(1));
            else if (line.matches("打包费|包装费|餐盒费") && i + 1 < lines.size() && packing == null) {
                packing = standaloneFen(lines.get(i + 1));
            }

            Matcher disc = DISCOUNT.matcher(line);
            if (disc.find()) {
                Long candidate = toFen(disc.group(1));
                if (candidate != null && (discount == null || candidate > discount)) discount = candidate;
            }

            // Dish match on store or checkout screen
            if (targetDish != null && !targetDish.isEmpty() && !line.matches(".*[¥￥].*")) {
                double score = dishSimilarity(targetDish, line);
                if (score > bestDishScore && score >= 0.45) {
                    Long adjacentPrice = null;
                    boolean adjCoupon = false;
                    for (int j = i + 1; j <= Math.min(lines.size() - 1, i + 5); j++) {
                        String cand = lines.get(j);
                        Matcher da = DISCOUNTED_AFTER.matcher(cand);
                        if (da.find()) { adjacentPrice = toFen(da.group(1)); adjCoupon = true; break; }
                        Matcher bc = PRICE_BEFORE_COUPON_TAG.matcher(cand);
                        if (bc.find()) { adjacentPrice = toFen(bc.group(1)); adjCoupon = true; break; }
                        Matcher bd = PRICE_BEFORE_DISCOUNT_TAG.matcher(cand);
                        if (bd.find()) { adjacentPrice = toFen(bd.group(1)); adjCoupon = false; break; }
                        if ((cand.equals("¥") || cand.equals("￥")) && j + 1 < lines.size()) {
                            Long joinedVal = toFen(lines.get(j + 1));
                            if (joinedVal != null && joinedVal > 0 && joinedVal <= 50_000L) { adjacentPrice = joinedVal; break; }
                        }
                        Matcher mp = LEADING_MONEY_PAIR.matcher(cand);
                        if (mp.find()) {
                            Long v1 = toFen(mp.group(1));
                            Long v2 = mp.group(2) != null ? toFen(mp.group(2)) : null;
                            if (v1 != null && v1 > 0 && v1 <= 50_000L) {
                                adjacentPrice = v1;
                                adjCoupon = v2 != null && v2 > v1;
                                break;
                            }
                        }
                        Long val = standaloneFen(cand);
                        if (val != null && val > 0 && val <= 50_000L) { adjacentPrice = val; break; }
                    }
                    if (adjacentPrice != null) {
                        bestDishScore = score;
                        matchedDish = line;
                        dishPrice = adjacentPrice;
                        dishPriceIsCoupon = adjCoupon;
                    }
                }
            }
        }

        // Prefer meal-only checkout total ("合计 ¥23.9" / "¥24.9 共减¥21.8") over auto-bundled membership card pay button ("立即支付 ¥26.8")
        if (mealTotal != null && mealTotal > 0) payable = mealTotal;
        else if (payButtonTotal != null && payButtonTotal > 0) payable = payButtonTotal;
        else if (payable == null && discountedDishTotal != null && checkout) payable = discountedDishTotal;

        if (checkout && payable != null && payable > 0) {
            List<String> effectiveCodes = claimedCodes == null ? new ArrayList<>() : new ArrayList<>(claimedCodes);
            if (hasStoreCouponOnCheckout && effectiveCodes.isEmpty()) effectiveCodes.add("已含店铺券");
            Long saneDiscount = (discount != null && discount <= 10_000L) ? discount : null;
            CheckoutOfferAnalyzer.AuditResult audit = CheckoutOfferAnalyzer.analyze(platform, payable, payButtonTotal, lines);
            Long optimized = audit.totalExtraNetSaveFen > 0 ? audit.optimizedCheckoutFen : null;
            List<String> savedLines = lines.size() > 60 ? new ArrayList<>(lines.subList(0, 60)) : new ArrayList<>(lines);
            return new PlatformQuote(
                    "live-" + platform + "-" + nowMillis,
                    platform,
                    targetMerchant,
                    matchedDish.isEmpty() ? targetDish : matchedDish,
                    dishImagePath,
                    QuoteKind.CHECKOUT_FINAL,
                    dishPrice,
                    delivery,
                    packing,
                    saneDiscount,
                    payable,
                    optimized,
                    audit.summary,
                    savedLines,
                    effectiveCodes,
                    nowMillis,
                    platform + "结算页实测（已含当前账户券）");
        }

        if ((store || searchCard) && (dishPrice != null || payable != null || discountedDishTotal != null)) {
            long subtotal = dishPrice != null ? dishPrice : (discountedDishTotal != null ? discountedDishTotal : payable);
            boolean alreadyCouponPrice = (dishPrice != null && dishPriceIsCoupon)
                    || (searchCard && discountedDishTotal != null && dishPrice == null);
            long computed = subtotal + (delivery == null ? 0L : delivery) + (packing == null ? 0L : packing);
            if (!alreadyCouponPrice && !store && discount != null) computed = Math.max(0L, computed - discount);
            return new PlatformQuote(
                    "live-" + platform + "-" + nowMillis,
                    platform,
                    targetMerchant,
                    matchedDish.isEmpty() ? targetDish : matchedDish,
                    dishImagePath,
                    alreadyCouponPrice ? QuoteKind.CHECKOUT_FINAL : QuoteKind.STORE_LISTED,
                    subtotal,
                    delivery,
                    packing,
                    discount,
                    alreadyCouponPrice ? subtotal : computed,
                    claimedCodes,
                    nowMillis,
                    searchCard ? platform + "搜索页神券/到手价" : platform + "门店实测价");
        }
        return null;
    }

    private static boolean hasInStoreDishCue(List<String> lines, String targetDish) {
        if (targetDish == null || targetDish.isEmpty()) return false;
        boolean hasDishMatch = false;
        boolean hasDishMeta = false;
        for (String line : lines) {
            if (!line.matches(".*[¥￥].*") && dishSimilarity(targetDish, line) >= 0.55) hasDishMatch = true;
            if (line.contains("月售") || line.contains("好评") || line.contains("选规格")
                    || line.contains("神券价") || line.contains("折后价") || line.contains("到手价")
                    || line.contains("已售") || line.contains("加购")) {
                hasDishMeta = true;
            }
        }
        return hasDishMatch && hasDishMeta;
    }

    private static boolean hasSearchResultCardCue(List<String> lines, String targetMerchant, String targetDish) {
        boolean hasStoreMatch = false;
        boolean hasDishOrPromoCue = false;
        for (String line : lines) {
            if (targetMerchant != null && !targetMerchant.isEmpty() && merchantSimilarity(targetMerchant, line) >= 0.55) {
                hasStoreMatch = true;
            }
            if (line.contains("神券价") || line.contains("到手价") || line.contains("预估到手") || line.contains("起送")
                    || (targetDish != null && !targetDish.isEmpty() && dishSimilarity(targetDish, line) >= 0.55)) {
                hasDishOrPromoCue = true;
            }
        }
        return hasStoreMatch && hasDishOrPromoCue;
    }

    /** Computes normalized cross-platform merchant similarity in [0, 1]. */
    public static double merchantSimilarity(String a, String b) {
        String na = cleanMerchant(a);
        String nb = cleanMerchant(b);
        if (na.isEmpty() || nb.isEmpty()) return 0.0;
        if (na.equals(nb)) return 1.0;
        if (na.contains(nb) || nb.contains(na)) return 0.88;
        return bigramDice(na, nb);
    }

    /** Computes normalized cross-platform dish similarity in [0, 1]. */
    public static double dishSimilarity(String a, String b) {
        String na = cleanDish(a);
        String nb = cleanDish(b);
        if (na.isEmpty() || nb.isEmpty()) return 0.0;
        if (na.equals(nb)) return 1.0;
        if (na.contains(nb) || nb.contains(na)) {
            double ratio = (double) Math.min(na.length(), nb.length()) / Math.max(na.length(), nb.length());
            return Math.max(0.75, ratio);
        }
        return bigramDice(na, nb);
    }

    public static String searchKeywordForMerchant(String merchant) {
        String cleaned = normalize(merchant)
                .replaceFirst("^(?:淘宝闪购|闪购|美团外卖|美团|购)(?=[\\p{IsHan}\\s])\\s*", "")
                .replaceAll("[（(][^）)]{1,18}[)）]$", "")
                .trim();
        int dot = cleaned.indexOf('·');
        if (dot >= 2) cleaned = cleaned.substring(0, dot).trim();
        int bullet = cleaned.indexOf('•');
        if (bullet >= 2) cleaned = cleaned.substring(0, bullet).trim();
        return cleaned.isEmpty() ? normalize(merchant) : cleaned;
    }

    private static String cleanMerchant(String text) {
        return normalize(text)
                .replaceAll("[（(][^）)]{1,16}[)）]", "")
                .replaceAll("[·•\\-—_\\s()（）【】\\[\\]<>›❯＞]+", "")
                .toLowerCase(Locale.ROOT);
    }

    private static String cleanDish(String text) {
        return normalize(text)
                .replaceAll("【[^】]{1,12}】", "")
                .replaceAll("\\[[^\\]]{1,12}\\]", "")
                .replaceAll("[+＋·•\\-—_\\s()（）【】\\[\\],，、/]+", "")
                .toLowerCase(Locale.ROOT);
    }

    private static double bigramDice(String a, String b) {
        if (a.length() < 2 || b.length() < 2) return a.equals(b) ? 1.0 : 0.0;
        Set<String> sa = bigrams(a), sb = bigrams(b);
        int overlap = 0;
        for (String gram : sa) if (sb.contains(gram)) overlap++;
        return (2.0 * overlap) / (sa.size() + sb.size());
    }

    private static Set<String> bigrams(String text) {
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i < text.length() - 1; i++) out.add(text.substring(i, i + 2));
        return out;
    }

    private static List<String> sanitize(List<String> rawLines) {
        List<String> out = new ArrayList<>();
        for (String line : rawLines) {
            if (line == null) continue;
            String clean = normalize(line);
            if (clean.isEmpty() || clean.length() > 160) continue;
            if (clean.matches(".*(?:1[3-9][0-9]{9}|收货地址|详细地址|隐私号码|联系电话|送至|联系不上|[0-9]+\\s*(?:栋|号楼|单元|室|房)|先生$|女士$|创建.*地点).*")) continue;
            out.add(clean);
        }
        return out;
    }

    private static Long standaloneFen(String text) {
        Matcher m = MONEY.matcher(text);
        if (!m.find()) return null;
        String num = m.group(1) != null ? m.group(1) : m.group(2);
        return m.find() ? null : toFen(num);
    }

    private static Long firstFen(String text) {
        Matcher m = Pattern.compile(NUM).matcher(text);
        return m.find() ? toFen(m.group(1)) : null;
    }

    private static Long toFen(String number) {
        try { return new BigDecimal(number).movePointRight(2).longValueExact(); }
        catch (RuntimeException e) { return null; }
    }

    private static String normalize(String text) {
        return text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\s+", " ").trim();
    }
}
