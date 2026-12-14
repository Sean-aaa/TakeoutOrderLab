package com.orderlab.takeout;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Audits on-screen extra discounts printed on a checkout page.
 * Examples:
 * - "店铺活动/券 关注可再领1元" -> net save ¥1.00 (cost ¥0)
 * - "闪购红包 购卡红包再减6元" + unchecked "30元超级吃货卡 ¥2.9" -> gross ¥6.00 - cost ¥2.90 = net save ¥3.10
 */
public final class CheckoutOfferAnalyzer {
    private static final String NUM = "([0-9]{1,4}(?:\\.[0-9]{1,2})?)(?![.0-9])";
    private static final Pattern FOLLOW_REWARD = Pattern.compile("关注(?:店铺)?可?再(?:领|减)\\s*[¥￥]?\\s*" + NUM + "\\s*元?");
    private static final Pattern GROUP_REWARD = Pattern.compile("(?:加群|进群)可?再(?:领|减)\\s*[¥￥]?\\s*" + NUM + "\\s*元?");
    private static final Pattern FAVORITE_REWARD = Pattern.compile("收藏(?:店铺)?可?再(?:领|减)\\s*[¥￥]?\\s*" + NUM + "\\s*元?");
    private static final Pattern CARD_EXTRA_SAVE = Pattern.compile("(?:购卡红包再减|红包再减)\\s*[¥￥yY]?\\s*" + NUM + "\\s*元?");
    private static final Pattern MEITUAN_UNCHECKED_RED_PACKET = Pattern.compile("(?:点击使用|待使用)\\s*[¥￥yY]?\\s*" + NUM + "\\s*元?(?:红包|神券)");
    private static final Pattern MEITUAN_PACK_EXPAND = Pattern.compile("本单膨胀(?:可减|至)\\s*[¥￥yY]?\\s*" + NUM + "\\s*元?");
    private static final Pattern MEITUAN_CURRENT_RED_PACKET = Pattern.compile("(?:美团红包|神券)\\s*[:：]?\\s*-\\s*[¥￥yY]\\s*" + NUM);
    private static final Pattern MONEY_TOKEN = Pattern.compile("[¥￥yY羊]\\s*" + NUM);

    private CheckoutOfferAnalyzer() { }

    public static final class ExtraOffer {
        public final String label;
        public final long grossSaveFen;
        public final long costFen;
        public final long netSaveFen;
        public final String actionHint;

        public ExtraOffer(String label, long grossSaveFen, long costFen, String actionHint) {
            this.label = label == null ? "" : label;
            this.grossSaveFen = Math.max(0L, grossSaveFen);
            this.costFen = Math.max(0L, costFen);
            this.netSaveFen = Math.max(0L, this.grossSaveFen - this.costFen);
            this.actionHint = actionHint == null ? "" : actionHint;
        }
    }

    public static final class AuditResult {
        public final long baseCheckoutFen;
        public final long optimizedCheckoutFen;
        public final long totalExtraNetSaveFen;
        public final List<ExtraOffer> offers;
        public final String summary;

        public AuditResult(long baseCheckoutFen, long optimizedCheckoutFen,
                           List<ExtraOffer> offers, String summary) {
            this.baseCheckoutFen = Math.max(0L, baseCheckoutFen);
            this.optimizedCheckoutFen = Math.max(0L, optimizedCheckoutFen);
            this.totalExtraNetSaveFen = Math.max(0L, this.baseCheckoutFen - this.optimizedCheckoutFen);
            this.offers = offers == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(offers));
            this.summary = summary == null ? "" : summary;
        }
    }

    /**
     * Analyzes real sanitized checkout lines (top + scrolled card section) to compute verifiable
     * net savings available right on this checkout screen.
     */
    public static AuditResult analyze(String platform, long baseCheckoutFen, Long payButtonFen, List<String> rawLines) {
        if (baseCheckoutFen <= 0 || rawLines == null || rawLines.isEmpty()) {
            return new AuditResult(baseCheckoutFen, baseCheckoutFen, Collections.emptyList(), "");
        }
        List<String> lines = new ArrayList<>();
        for (String raw : rawLines) {
            if (raw == null) continue;
            String clean = Normalizer.normalize(raw, Normalizer.Form.NFKC).replaceAll("\\s+", " ").trim();
            if (!clean.isEmpty() && clean.length() <= 160) lines.add(clean);
        }

        List<ExtraOffer> offers = new ArrayList<>();

        // 1. Free store follow / group / favorite coupons explicitly displayed on checkout screen
        Long followFen = null;
        Long groupFen = null;
        Long favFen = null;
        Long cardExtraBoostFen = null;
        Long mtExpandToFen = null;
        Long mtCurrentPacketFen = null;
        Long mtUncheckedPacketFen = null;
        boolean hasPreCouponMarker = false;

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.contains("券前") || line.equals("待使用")) hasPreCouponMarker = true;
            Matcher mu = MEITUAN_UNCHECKED_RED_PACKET.matcher(line);
            if (mu.find()) {
                Long v = toFen(mu.group(1));
                if (v != null && v > 0 && v <= 5_000L && (mtUncheckedPacketFen == null || v > mtUncheckedPacketFen)) {
                    mtUncheckedPacketFen = v;
                }
            } else if (line.equals("待使用") && i + 1 < lines.size()) {
                Matcher nu = Pattern.compile("^" + NUM + "\\s*元?(?:红包|神券)$").matcher(lines.get(i + 1));
                if (nu.find()) {
                    Long v = toFen(nu.group(1));
                    if (v != null && v > 0 && v <= 5_000L && (mtUncheckedPacketFen == null || v > mtUncheckedPacketFen)) {
                        mtUncheckedPacketFen = v;
                    }
                }
            }
            Matcher fm = FOLLOW_REWARD.matcher(line);
            if (fm.find()) {
                Long v = toFen(fm.group(1));
                if (v != null && v > 0 && v <= 2_000L && (followFen == null || v > followFen)) followFen = v;
            }
            Matcher gm = GROUP_REWARD.matcher(line);
            if (gm.find()) {
                Long v = toFen(gm.group(1));
                if (v != null && v > 0 && v <= 2_000L && (groupFen == null || v > groupFen)) groupFen = v;
            }
            Matcher fam = FAVORITE_REWARD.matcher(line);
            if (fam.find()) {
                Long v = toFen(fam.group(1));
                if (v != null && v > 0 && v <= 2_000L && (favFen == null || v > favFen)) favFen = v;
            }
            Matcher cm = CARD_EXTRA_SAVE.matcher(line);
            if (cm.find()) {
                Long v = toFen(cm.group(1));
                if (v != null && v > 0 && v <= 5_000L && (cardExtraBoostFen == null || v > cardExtraBoostFen)) {
                    cardExtraBoostFen = v;
                }
            }
            Matcher me = MEITUAN_PACK_EXPAND.matcher(line);
            if (me.find()) {
                Long v = toFen(me.group(1));
                if (v != null && v > 0 && v <= 5_000L && (mtExpandToFen == null || v > mtExpandToFen)) {
                    mtExpandToFen = v;
                }
            }
            Matcher mr = MEITUAN_CURRENT_RED_PACKET.matcher(line);
            if (mr.find()) {
                Long v = toFen(mr.group(1));
                if (v != null && v > 0 && (mtCurrentPacketFen == null || v > mtCurrentPacketFen)) {
                    mtCurrentPacketFen = v;
                }
            } else if ((line.equals("美团红包") || line.equals("神券")) && i + 1 < lines.size()) {
                Matcher nr = Pattern.compile("^-\\s*[¥￥]\\s*" + NUM).matcher(lines.get(i + 1));
                if (nr.find()) {
                    Long v = toFen(nr.group(1));
                    if (v != null && v > 0 && (mtCurrentPacketFen == null || v > mtCurrentPacketFen)) {
                        mtCurrentPacketFen = v;
                    }
                }
            }
        }

        if (followFen != null) {
            offers.add(new ExtraOffer("店铺关注券", followFen, 0L,
                    "点「店铺活动/券」关注再领" + OrderAnalysis.money(followFen)));
        }
        if (groupFen != null) {
            offers.add(new ExtraOffer("店铺进群券", groupFen, 0L,
                    "点「店铺活动/券」加群再领" + OrderAnalysis.money(groupFen)));
        }
        if (favFen != null && followFen == null) {
            offers.add(new ExtraOffer("收藏店铺券", favFen, 0L,
                    "收藏店铺再领" + OrderAnalysis.money(favFen)));
        }

        // 2. Super Foodie Card (超级吃货卡) net savings: ONLY when card is NOT already bundled into 立即支付
        //    AND its real purchase price (e.g. ¥2.9 / OCR y2.9) was actually observed on this checkout screen!
        boolean cardAlreadyBundled = payButtonFen != null && payButtonFen > baseCheckoutFen + 50L;
        if (cardExtraBoostFen != null && !cardAlreadyBundled) {
            Long cardCostFen = findMembershipCardCost(lines, "超级吃货卡", "吃货卡", "购卡后", "爆红包", "本单立减", "本单立減");
            if (cardCostFen != null && cardExtraBoostFen > cardCostFen) {
                long net = cardExtraBoostFen - cardCostFen;
                offers.add(new ExtraOffer("超级吃货卡", cardExtraBoostFen, cardCostFen,
                        "勾" + OrderAnalysis.money(cardCostFen) + "吃货卡(红包再减" + OrderAnalysis.money(cardExtraBoostFen)
                                + "，净省" + OrderAnalysis.money(net) + ")"));
            }
        }

        // 2b. Meituan unchecked available red packet on checkout (e.g. "券前 ¥38.7" + "点击使用15元红包" / "待使用 15元红包")
        if (OrderAnalysis.MEITUAN.equals(platform) && mtUncheckedPacketFen != null
                && (hasPreCouponMarker || mtCurrentPacketFen == null)) {
            long capped = Math.min(baseCheckoutFen, mtUncheckedPacketFen);
            if (capped > 0) {
                offers.add(new ExtraOffer("美团待用红包", capped, 0L,
                        "点「美团红包」勾选待使用" + OrderAnalysis.money(capped) + "红包"));
            }
        }

        // 3. Meituan 神券包 net savings (only if expansion beats current red packet AND pack cost was observed)
        if (OrderAnalysis.MEITUAN.equals(platform) && mtExpandToFen != null && mtCurrentPacketFen != null
                && mtExpandToFen > mtCurrentPacketFen) {
            long grossExtra = mtExpandToFen - mtCurrentPacketFen;
            Long packCost = findMembershipCardCost(lines, "神券包");
            if (packCost != null && grossExtra > packCost) {
                long net = grossExtra - packCost;
                offers.add(new ExtraOffer("美团神券包", grossExtra, packCost,
                        "购" + OrderAnalysis.money(packCost) + "神券包净省" + OrderAnalysis.money(net)));
            }
        }

        long totalNet = 0L;
        List<String> parts = new ArrayList<>();
        for (ExtraOffer offer : offers) {
            totalNet += offer.netSaveFen;
            parts.add(offer.actionHint);
        }
        long optimized = Math.max(0L, baseCheckoutFen - totalNet);
        return new AuditResult(baseCheckoutFen, optimized, offers, String.join("；", parts));
    }

    /**
     * Reads the real sale price of a membership card (e.g. "¥2.9 ¥30" -> 290 fen) near the card section.
     * Ignores original crossed-out prices (>= ¥20) and per-voucher labels ("¥5起×6张" / "本单立减¥5").
     */
    private static Long findMembershipCardCost(List<String> lines, String... markers) {
        Long bestCost = null;
        for (int idx = 0; idx < lines.size(); idx++) {
            String markerLine = lines.get(idx);
            boolean hit = false;
            for (String m : markers) {
                if (markerLine.contains(m)) { hit = true; break; }
            }
            if (!hit) continue;
            int start = Math.max(0, idx - 4);
            int end = Math.min(lines.size() - 1, idx + 12);
            for (int i = start; i <= end; i++) {
                String line = lines.get(i);
                if (line.contains("立减") || line.contains("立減") || line.contains("再减") || line.contains("起") || line.contains("×")
                        || line.contains("已优惠") || line.contains("立即支付") || line.contains("合计")
                        || line.contains("配送") || line.contains("打包") || line.contains("优惠后")) continue;
                Matcher m = MONEY_TOKEN.matcher(line);
                while (m.find()) {
                    Long val = toFen(m.group(1));
                    if (val == null || val < 100L || val > 1_500L) continue;
                    if (bestCost == null || val < bestCost) bestCost = val;
                }
            }
        }
        return bestCost;
    }

    private static Long toFen(String number) {
        try { return new BigDecimal(number).movePointRight(2).longValueExact(); }
        catch (RuntimeException e) { return null; }
    }
}
