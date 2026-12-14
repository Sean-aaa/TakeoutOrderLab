package com.orderlab.takeout;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cross-platform price recalculation and comparison engine (Meituan vs Taobao Flash Sale).
 * All monetary calculations use integer fen.
 */
public final class PriceCompareEngine {
    private PriceCompareEngine() { }

    public enum OptionStatus {
        LIVE_CHECKOUT_VERIFIED("结算页实测"),
        STORE_WITH_PROMO("门店实价+密令"),
        HISTORICAL_WITH_PROMO("跨平台历史+密令"),
        ORDER_WITH_PROMO("原价+密令重算"),
        NEEDS_LIVE_CHECK("待去App领密令实测");

        public final String label;
        OptionStatus(String label) { this.label = label; }
    }

    public static final class PlatformOption {
        public final String platform;
        public final Long totalFen;
        public final Long rawCheckoutFen;
        public final Long voucherDiscountFen;
        public final OptionStatus status;
        public final List<String> appliedPromoCodes;
        public final String detailNote;
        public final String extraOffersSummary;
        public final String dishImagePath;
        public final List<String> checkoutLines;

        public PlatformOption(String platform, Long totalFen, Long voucherDiscountFen, OptionStatus status,
                              List<String> appliedPromoCodes, String detailNote, String dishImagePath) {
            this(platform, totalFen, totalFen, voucherDiscountFen, status, appliedPromoCodes, detailNote, "", dishImagePath, Collections.emptyList());
        }

        public PlatformOption(String platform, Long totalFen, Long rawCheckoutFen, Long voucherDiscountFen, OptionStatus status,
                              List<String> appliedPromoCodes, String detailNote, String extraOffersSummary,
                              String dishImagePath, List<String> checkoutLines) {
            this.platform = platform;
            this.totalFen = totalFen;
            this.rawCheckoutFen = rawCheckoutFen;
            this.voucherDiscountFen = voucherDiscountFen;
            this.status = status;
            this.appliedPromoCodes = appliedPromoCodes == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(appliedPromoCodes));
            this.detailNote = detailNote == null ? "" : detailNote;
            this.extraOffersSummary = extraOffersSummary == null ? "" : extraOffersSummary;
            this.dishImagePath = dishImagePath == null ? "" : dishImagePath;
            this.checkoutLines = checkoutLines == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(checkoutLines));
        }
    }

    /** Card model displayed in the UI: dish thumbnail, dish name, store name, best price, and savings. */
    public static final class ComparisonCard {
        public final String orderKey;
        public final String dishName;
        public final String dishOptions;
        public final int dishQuantity;
        public final String merchant;
        public final String dishImagePath;
        public final String originalPlatform;
        public final Long originalTotalFen;
        public final String orderDate;
        public final PlatformOption meituanOption;
        public final PlatformOption taobaoOption;
        public final String bestPlatform;
        public final Long bestTotalFen;
        public final long savingsFen;
        public final boolean foundBetterDeal;
        public final List<String> winningPromoCodes;

        public ComparisonCard(String orderKey, String dishName, String dishOptions, int dishQuantity,
                              String merchant, String dishImagePath, String originalPlatform,
                              Long originalTotalFen, String orderDate, PlatformOption meituanOption,
                              PlatformOption taobaoOption, String bestPlatform, Long bestTotalFen,
                              long savingsFen, boolean foundBetterDeal, List<String> winningPromoCodes) {
            this.orderKey = orderKey;
            this.dishName = dishName;
            this.dishOptions = dishOptions;
            this.dishQuantity = dishQuantity;
            this.merchant = merchant;
            this.dishImagePath = dishImagePath == null ? "" : dishImagePath;
            this.originalPlatform = originalPlatform;
            this.originalTotalFen = originalTotalFen;
            this.orderDate = orderDate;
            this.meituanOption = meituanOption;
            this.taobaoOption = taobaoOption;
            this.bestPlatform = bestPlatform;
            this.bestTotalFen = bestTotalFen;
            this.savingsFen = savingsFen;
            this.foundBetterDeal = foundBetterDeal;
            this.winningPromoCodes = winningPromoCodes == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(winningPromoCodes));
        }
    }

    public static List<ComparisonCard> compareReport(OrderAnalysis.Report report,
                                                     List<LivePriceQuoteParser.PlatformQuote> liveQuotes,
                                                     List<PromoCodeCatalog.PromoEntry> promoEntries,
                                                     Map<String, String> dishImagesByKey) {
        if (report == null || report.orders.isEmpty()) return Collections.emptyList();
        List<ComparisonCard> cards = new ArrayList<>();
        for (OrderAnalysis.Order order : report.orders) {
            if (order.cancelled || order.refunded) continue;
            cards.add(compareOrder(order, report.orders, liveQuotes, promoEntries, dishImagesByKey));
        }
        return Collections.unmodifiableList(cards);
    }

    public static ComparisonCard compareOrder(OrderAnalysis.Order order,
                                              List<OrderAnalysis.Order> allOrders,
                                              List<LivePriceQuoteParser.PlatformQuote> liveQuotes,
                                              List<PromoCodeCatalog.PromoEntry> promoEntries,
                                              Map<String, String> dishImagesByKey) {
        String key = orderKey(order);
        String merchant = order.merchant.isEmpty() ? "商家待确认" : order.merchant;
        String dishName = primaryDishName(order);
        String dishOptions = primaryDishOptions(order);
        int dishQty = primaryDishQuantity(order);
        Long originalTotalFen = resolveOriginalTotal(order);

        PlatformOption meituan = evaluatePlatform(OrderAnalysis.MEITUAN, order, dishName, originalTotalFen,
                allOrders, liveQuotes, promoEntries);
        PlatformOption taobao = evaluatePlatform(OrderAnalysis.TAOBAO_ELEME, order, dishName, originalTotalFen,
                allOrders, liveQuotes, promoEntries);

        String bestPlatform = order.source;
        Long bestTotal = originalTotalFen;
        List<String> winningCodes = Collections.emptyList();

        if (meituan.totalFen != null && (bestTotal == null || meituan.totalFen < bestTotal)) {
            bestTotal = meituan.totalFen;
            bestPlatform = OrderAnalysis.MEITUAN;
            winningCodes = meituan.appliedPromoCodes;
        }
        if (taobao.totalFen != null && (bestTotal == null || taobao.totalFen < bestTotal)) {
            bestTotal = taobao.totalFen;
            bestPlatform = OrderAnalysis.TAOBAO_ELEME;
            winningCodes = taobao.appliedPromoCodes;
        }

        long savings = (originalTotalFen != null && bestTotal != null && bestTotal < originalTotalFen)
                ? (originalTotalFen - bestTotal) : 0L;
        boolean foundBetter = savings > 0L;

        String imagePath = resolveDishImage(order, dishName, meituan, taobao, dishImagesByKey);

        return new ComparisonCard(
                key, dishName, dishOptions, dishQty, merchant, imagePath,
                order.source, originalTotalFen, order.date,
                meituan, taobao, bestPlatform, bestTotal, savings, foundBetter,
                winningCodes);
    }

    private static PlatformOption evaluatePlatform(String platform, OrderAnalysis.Order order, String dishName,
                                                   Long originalTotalFen, List<OrderAnalysis.Order> allOrders,
                                                   List<LivePriceQuoteParser.PlatformQuote> liveQuotes,
                                                   List<PromoCodeCatalog.PromoEntry> promoEntries) {
        // Only trust prices captured directly on the platform checkout screen.
        LivePriceQuoteParser.PlatformQuote quote = findBestLiveQuote(platform, order.merchant, dishName, liveQuotes);
        if (quote != null && quote.kind == LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL && quote.finalTotalFen != null) {
            Long rawCheckout = quote.finalTotalFen;
            Long effectiveTotal = rawCheckout;
            String note = quote.sourceNote.isEmpty() ? "结算页实测总价" : quote.sourceNote;
            String extraSummary = quote.extraOffersSummary;
            if (quote.optimizedTotalFen != null && quote.optimizedTotalFen > 0 && quote.optimizedTotalFen < rawCheckout) {
                effectiveTotal = quote.optimizedTotalFen;
                note = "结算页实测 " + OrderAnalysis.money(rawCheckout)
                        + (extraSummary.isEmpty() ? "" : "｜" + extraSummary);
            }
            return new PlatformOption(
                    platform, effectiveTotal, rawCheckout, quote.platformDiscountFen,
                    OptionStatus.LIVE_CHECKOUT_VERIFIED,
                    quote.appliedPromoCodes,
                    note, extraSummary,
                    quote.dishImagePath, quote.checkoutLines);
        }

        // Fallback to a matching historical order on the target platform.
        OrderAnalysis.Order sibling = findHistoricalSibling(platform, order, dishName, allOrders);
        if (sibling != null) {
            Long siblingTotal = resolveOriginalTotal(sibling);
            if (siblingTotal != null) {
                String note = "同店同菜历史实付（" + (sibling.date.isEmpty() ? "近期" : sibling.date) + "）";
                return new PlatformOption(platform, siblingTotal, siblingTotal, null,
                        OptionStatus.HISTORICAL_WITH_PROMO, Collections.emptyList(), note, "", "", Collections.emptyList());
            }
        }

        // On the original platform, show historical paid total until checkout is re-checked.
        if (platform.equals(order.source) && originalTotalFen != null) {
            return new PlatformOption(platform, originalTotalFen, originalTotalFen, null,
                    OptionStatus.HISTORICAL_WITH_PROMO, Collections.emptyList(),
                    "历史订单实付（未进入结算页重测）", "", "", Collections.emptyList());
        }

        // Leave price unset when the target platform checkout has not been verified.
        List<String> availableCodes = enabledCodes(platform, promoEntries);
        return new PlatformOption(platform, null, null, null, OptionStatus.NEEDS_LIVE_CHECK, availableCodes,
                "未进入" + platform + "结算页实测", "", "", Collections.emptyList());
    }

    /**
     * Picks the best valid voucher combination for one platform:
     * at most ONE non-stackable platform red packet + all applicable stackable merchant vouchers.
     */
    public static VoucherApplication bestVoucherCombo(String platform, long baseFen,
                                                      List<PromoCodeCatalog.PromoEntry> promoEntries) {
        if (promoEntries == null || baseFen <= 0) return new VoucherApplication(0L, Collections.emptyList());
        PromoCodeCatalog.PromoEntry bestPrimary = null;
        List<PromoCodeCatalog.PromoEntry> stackables = new ArrayList<>();

        for (PromoCodeCatalog.PromoEntry entry : promoEntries) {
            if (entry == null || !entry.enabled || !platform.equals(entry.platform)) continue;
            PromoCodeCatalog.ClaimedVoucher v = entry.claimedVoucher;
            if (v == null || !v.appliesTo(baseFen)) continue;
            if (v.stackable) {
                stackables.add(entry);
            } else if (bestPrimary == null || v.discountFen > bestPrimary.claimedVoucher.discountFen) {
                bestPrimary = entry;
            }
        }

        long totalDiscount = 0L;
        List<String> usedCodes = new ArrayList<>();
        if (bestPrimary != null) {
            totalDiscount += bestPrimary.claimedVoucher.discountFen;
            usedCodes.add(bestPrimary.shortLabel());
        }
        for (PromoCodeCatalog.PromoEntry s : stackables) {
            totalDiscount += s.claimedVoucher.discountFen;
            usedCodes.add(s.shortLabel());
        }
        if (totalDiscount > baseFen) totalDiscount = baseFen;
        return new VoucherApplication(totalDiscount, usedCodes);
    }

    public static final class VoucherApplication {
        public final long totalDiscountFen;
        public final List<String> usedCodes;

        public VoucherApplication(long totalDiscountFen, List<String> usedCodes) {
            this.totalDiscountFen = totalDiscountFen;
            this.usedCodes = Collections.unmodifiableList(new ArrayList<>(usedCodes));
        }
    }

    private static LivePriceQuoteParser.PlatformQuote findBestLiveQuote(String platform, String merchant, String dishName,
                                                                        List<LivePriceQuoteParser.PlatformQuote> quotes) {
        if (quotes == null || quotes.isEmpty()) return null;
        LivePriceQuoteParser.PlatformQuote best = null;
        double bestScore = 0.0;
        for (LivePriceQuoteParser.PlatformQuote q : quotes) {
            if (q == null || !platform.equals(q.platform) || q.finalTotalFen == null) continue;
            if (q.kind != LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL) continue;
            double mScore = LivePriceQuoteParser.merchantSimilarity(merchant, q.merchant);
            double dScore = LivePriceQuoteParser.dishSimilarity(dishName, q.dishName);
            if (mScore < 0.50 && !(mScore >= 0.35 && dScore >= 0.60)) continue;
            double combined = mScore * 0.55 + dScore * 0.45;
            if (best == null || combined > bestScore + 0.01
                    || (Math.abs(combined - bestScore) <= 0.01 && q.capturedAtMillis > best.capturedAtMillis)) {
                best = q;
                bestScore = combined;
            }
        }
        return best;
    }

    private static OrderAnalysis.Order findHistoricalSibling(String targetPlatform, OrderAnalysis.Order current,
                                                             String dishName, List<OrderAnalysis.Order> allOrders) {
        if (allOrders == null || targetPlatform.equals(current.source)) return null;
        OrderAnalysis.Order best = null;
        Long bestTotal = null;
        for (OrderAnalysis.Order candidate : allOrders) {
            if (candidate == current || candidate.cancelled || candidate.refunded) continue;
            if (!targetPlatform.equals(candidate.source)) continue;
            if (LivePriceQuoteParser.merchantSimilarity(current.merchant, candidate.merchant) < 0.60) continue;
            String candidateDish = primaryDishName(candidate);
            if (LivePriceQuoteParser.dishSimilarity(dishName, candidateDish) < 0.55) continue;
            Long total = resolveOriginalTotal(candidate);
            if (total == null) continue;
            if (best == null || total < bestTotal) {
                best = candidate;
                bestTotal = total;
            }
        }
        return best;
    }

    public static String orderKey(OrderAnalysis.Order order) {
        if (order == null) return "";
        if (!order.orderId.isEmpty()) return order.source + "|" + order.merchant + "|" + order.orderId;
        return order.source + "|" + order.merchant + "|" + primaryDishName(order) + "|" + order.date;
    }

    public static String primaryDishName(OrderAnalysis.Order order) {
        if (order == null || order.items.isEmpty()) return "待确认菜品";
        OrderAnalysis.Item best = null;
        for (OrderAnalysis.Item item : order.items) {
            if (item == null || item.name == null || item.name.isEmpty()) continue;
            if (isPackagingOrNoteItem(item.name)) continue;
            if (best == null) { best = item; continue; }
            long curPrice = item.paidFen != null ? item.paidFen : (item.detailPriceFen != null ? item.detailPriceFen : 0L);
            long bestPrice = best.paidFen != null ? best.paidFen : (best.detailPriceFen != null ? best.detailPriceFen : 0L);
            if (curPrice > bestPrice) best = item;
        }
        if (best == null) best = order.items.get(0);
        int realCount = 0;
        for (OrderAnalysis.Item item : order.items) {
            if (item != null && !isPackagingOrNoteItem(item.name)) realCount++;
        }
        if (realCount <= 1) return best.name;
        return best.name + " 等" + realCount + "件";
    }

    private static boolean isPackagingOrNoteItem(String name) {
        if (name == null) return true;
        return name.contains("我要分装") || name.contains("实付不满") || name.contains("餐具")
                || name.contains("打包盒") || name.contains("袋子") || name.contains("单点不送")
                || name.matches("^(?:特辣|微辣|不辣|中辣|重辣|大份|小份|中份)(?:[（(].*)?$");
    }

    public static String primaryDishOptions(OrderAnalysis.Order order) {
        if (order == null || order.items.isEmpty()) return "";
        return order.items.get(0).options;
    }

    public static int primaryDishQuantity(OrderAnalysis.Order order) {
        if (order == null || order.items.isEmpty()) return 1;
        int total = 0;
        for (OrderAnalysis.Item item : order.items) total += Math.max(1, item.quantity);
        return Math.max(1, total);
    }

    public static Long resolveOriginalTotal(OrderAnalysis.Order order) {
        if (order == null) return null;
        if (order.orderPaidFen != null) return order.orderPaidFen;
        long sum = 0L;
        boolean hasItemPrice = false;
        for (OrderAnalysis.Item item : order.items) {
            if (item.paidFen != null) { sum += item.paidFen; hasItemPrice = true; }
            else if (item.detailPriceFen != null) { sum += item.detailPriceFen; hasItemPrice = true; }
        }
        if (!hasItemPrice) return null;
        if (order.deliveryFeeFen != null) sum += order.deliveryFeeFen;
        if (order.packingFeeFen != null) sum += order.packingFeeFen;
        return sum;
    }

    private static String resolveDishImage(OrderAnalysis.Order order, String dishName,
                                           PlatformOption meituan, PlatformOption taobao,
                                           Map<String, String> dishImagesByKey) {
        if (dishImagesByKey != null) {
            for (String captureId : order.captureIds) {
                String path = dishImagesByKey.get("capture:" + captureId);
                if (path != null && !path.isEmpty()) return path;
            }
            // For multi-dish orders, use the first valid dish thumbnail as the card icon.
            for (OrderAnalysis.Item item : order.items) {
                if (item == null || isPackagingOrNoteItem(item.name)) continue;
                String byItem = dishImagesByKey.get("dish:" + item.name);
                if (byItem != null && !byItem.isEmpty()) return byItem;
            }
            String exact = dishImagesByKey.get("dish:" + dishName);
            if (exact != null && !exact.isEmpty()) return exact;
            for (OrderAnalysis.Item item : order.items) {
                if (item == null || isPackagingOrNoteItem(item.name)) continue;
                for (Map.Entry<String, String> entry : dishImagesByKey.entrySet()) {
                    if (entry.getKey().startsWith("dish:") && entry.getValue() != null && !entry.getValue().isEmpty()) {
                        String storedName = entry.getKey().substring(5);
                        if (LivePriceQuoteParser.dishSimilarity(item.name, storedName) >= 0.60) {
                            return entry.getValue();
                        }
                    }
                }
            }
            for (Map.Entry<String, String> entry : dishImagesByKey.entrySet()) {
                if (entry.getKey().startsWith("dish:") && entry.getValue() != null && !entry.getValue().isEmpty()) {
                    String storedName = entry.getKey().substring(5);
                    if (LivePriceQuoteParser.dishSimilarity(dishName, storedName) >= 0.60) {
                        return entry.getValue();
                    }
                }
            }
        }
        if (taobao != null && !taobao.dishImagePath.isEmpty()) return taobao.dishImagePath;
        if (meituan != null && !meituan.dishImagePath.isEmpty()) return meituan.dishImagePath;
        return "";
    }

    /**
     * Filters and deduplicates historical comparison cards by store name (or dish name).
     * Prefers cards with real dual-platform checkout verification and a dish thumbnail.
     */
    public static List<ComparisonCard> searchCards(List<ComparisonCard> allCards, String rawQuery) {
        if (allCards == null || allCards.isEmpty() || rawQuery == null) return Collections.emptyList();
        String q = rawQuery.trim();
        if (q.isEmpty()) return Collections.emptyList();
        String normQ = normalizeSearchToken(q);
        List<ComparisonCard> matched = new ArrayList<>();
        for (ComparisonCard card : allCards) {
            if (card == null) continue;
            if ("商家待确认".equals(card.merchant) && "待确认菜品".equals(card.dishName)) continue;
            String normM = normalizeSearchToken(card.merchant);
            String normD = normalizeSearchToken(card.dishName);
            boolean hit = (!normQ.isEmpty() && (normM.contains(normQ) || normD.contains(normQ)))
                    || LivePriceQuoteParser.merchantSimilarity(q, card.merchant) >= 0.45;
            if (!hit) continue;
            mergeDedupCard(matched, card);
        }
        matched.sort((a, b) -> {
            int scoreDiff = Integer.compare(cardRichness(b), cardRichness(a));
            if (scoreDiff != 0) return scoreDiff;
            return Long.compare(b.savingsFen, a.savingsFen);
        });
        return Collections.unmodifiableList(matched);
    }

    public static void mergeDedupCard(List<ComparisonCard> target, ComparisonCard candidate) {
        if (target == null || candidate == null) return;
        for (int i = 0; i < target.size(); i++) {
            ComparisonCard existing = target.get(i);
            if (LivePriceQuoteParser.merchantSimilarity(existing.merchant, candidate.merchant) >= 0.72
                    && LivePriceQuoteParser.dishSimilarity(existing.dishName, candidate.dishName) >= 0.60) {
                if (cardRichness(candidate) > cardRichness(existing)) {
                    target.set(i, candidate);
                }
                return;
            }
        }
        target.add(candidate);
    }

    public static int cardRichness(ComparisonCard card) {
        if (card == null) return 0;
        int score = 0;
        if (!"商家待确认".equals(card.merchant)) score += 10;
        if (!"待确认菜品".equals(card.dishName)) score += 6;
        if (!card.dishImagePath.isEmpty()) score += 8;
        if (card.meituanOption != null && card.meituanOption.status == OptionStatus.LIVE_CHECKOUT_VERIFIED) score += 12;
        if (card.taobaoOption != null && card.taobaoOption.status == OptionStatus.LIVE_CHECKOUT_VERIFIED) score += 12;
        if (card.foundBetterDeal) score += 5;
        return score;
    }

    private static String normalizeSearchToken(String s) {
        if (s == null) return "";
        return s.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[\\s·•・()（）【】\\[\\]_-]+", "");
    }

    private static List<String> enabledCodes(String platform, List<PromoCodeCatalog.PromoEntry> entries) {
        if (entries == null) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (PromoCodeCatalog.PromoEntry entry : entries) {
            if (entry != null && entry.enabled && platform.equals(entry.platform)) out.add(entry.shortLabel());
        }
        return out;
    }

    private static List<String> mergeCodes(List<String> first, List<String> second) {
        Set<String> merged = new LinkedHashSet<>();
        if (first != null) merged.addAll(first);
        if (second != null) merged.addAll(second);
        return new ArrayList<>(merged);
    }
}
