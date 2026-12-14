package com.orderlab.takeout;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class PriceCompareEngineTest {
    private static OrderAnalysis.Report acceptanceReport() {
        String body = "来源：淘宝闪购\n商家：示例饭馆\n订单号：20261208000001\n日期：2026-12-08\n状态：已送达\n"
                + "菜名：【超值套餐】两荤两素随心选+米饭 数量：1 单品实付：22.80\n"
                + "套餐选菜：西红柿炒鸡蛋/锅包肉/土豆炖鸡腿/炝炒小油菜\n"
                + "订单实付：24.60\n配送费：0.80\n打包费：1.00";
        return OrderAnalysis.analyze(Collections.singletonList(new OrderAnalysis.Capture("acc-1", body, "淘宝闪购")));
    }

    @Test public void selectsCheaperPlatformAndPreservesDishImageNameMerchantAndTotalPrice() {
        OrderAnalysis.Report report = acceptanceReport();
        List<LivePriceQuoteParser.PlatformQuote> quotes = Arrays.asList(
                new LivePriceQuoteParser.PlatformQuote("q-mt", OrderAnalysis.MEITUAN, "示例饭馆",
                        "两荤两素随心选+米饭", "/local/mt.jpg", LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL,
                        2300L, 150L, 100L, 500L, 2050L, List.of("11525 甄选好店叠加券"), 100L, "美团结算页"),
                new LivePriceQuoteParser.PlatformQuote("q-tb", OrderAnalysis.TAOBAO_ELEME, "示例饭馆",
                        "【超值套餐】两荤两素随心选+米饭", "/local/tb.jpg", LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL,
                        2280L, 80L, 100L, 700L, 1760L, List.of("188906 闪购商家叠加券"), 200L, "淘宝结算页"));

        Map<String, String> images = new LinkedHashMap<>();
        images.put("capture:acc-1", "/local/order_crop.jpg");

        List<PriceCompareEngine.ComparisonCard> cards = PriceCompareEngine.compareReport(
                report, quotes, PromoCodeCatalog.defaultEntries(), images);
        assertEquals(1, cards.size());
        PriceCompareEngine.ComparisonCard card = cards.get(0);
        assertEquals("【超值套餐】两荤两素随心选+米饭", card.dishName);
        assertEquals("示例饭馆", card.merchant);
        assertEquals("/local/order_crop.jpg", card.dishImagePath);
        assertEquals(Long.valueOf(2460L), card.originalTotalFen);
        assertEquals(Long.valueOf(1760L), card.bestTotalFen);
        assertEquals(700L, card.savingsFen);
        assertTrue(card.foundBetterDeal);
        assertEquals(OrderAnalysis.TAOBAO_ELEME, card.bestPlatform);
    }

    @Test public void checkoutFinalQuoteNeverDoubleSubtractsClaimedStackPromos() {
        OrderAnalysis.Report report = acceptanceReport();
        List<PromoCodeCatalog.PromoEntry> promos = new ArrayList<>();
        for (PromoCodeCatalog.PromoEntry p : PromoCodeCatalog.defaultEntries()) {
            if ("188906".equals(p.code)) {
                promos.add(p.withVoucher(new PromoCodeCatalog.ClaimedVoucher(2000L, 700L, true, true, 1L, "满20叠减7")));
            } else promos.add(p);
        }
        List<LivePriceQuoteParser.PlatformQuote> quotes = Collections.singletonList(
                new LivePriceQuoteParser.PlatformQuote("q-tb", OrderAnalysis.TAOBAO_ELEME, "示例饭馆",
                        "【超值套餐】两荤两素随心选+米饭", "", LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL,
                        2280L, 80L, 100L, 700L, 1760L, List.of("188906 闪购商家叠加券"), 200L, "已叠券结算价"));

        PriceCompareEngine.ComparisonCard card = PriceCompareEngine.compareReport(
                report, quotes, promos, Collections.emptyMap()).get(0);
        assertEquals(Long.valueOf(1760L), card.taobaoOption.totalFen);
        assertEquals(PriceCompareEngine.OptionStatus.LIVE_CHECKOUT_VERIFIED, card.taobaoOption.status);
    }

    @Test public void storeListedQuoteAppliesStackable188906And11525Cleanly() {
        List<PromoCodeCatalog.PromoEntry> promos = new ArrayList<>();
        for (PromoCodeCatalog.PromoEntry p : PromoCodeCatalog.defaultEntries()) {
            if ("188906".equals(p.code)) {
                promos.add(p.withVoucher(new PromoCodeCatalog.ClaimedVoucher(2800L, 700L, true, true, 1L, "满28叠减7")));
            } else if ("11525".equals(p.code)) {
                promos.add(p.withVoucher(new PromoCodeCatalog.ClaimedVoucher(2500L, 500L, true, true, 1L, "满25叠减5")));
            }
        }
        assertEquals(700L, PriceCompareEngine.bestVoucherCombo(OrderAnalysis.TAOBAO_ELEME, 3200L, promos).totalDiscountFen);
        assertEquals(0L, PriceCompareEngine.bestVoucherCombo(OrderAnalysis.TAOBAO_ELEME, 2000L, promos).totalDiscountFen);
        assertEquals(500L, PriceCompareEngine.bestVoucherCombo(OrderAnalysis.MEITUAN, 2600L, promos).totalDiscountFen);
    }

    @Test public void parsesRealTaobaoAndMeituanCheckoutScreenshotsAccurately() {
        // Real Taobao screenshot 2: 老地方烧烤 香辣钉螺 (188906 店铺活动/券 -¥7, 合计 ¥10.5 vs 立即支付 ¥13.4 with 2.9 card)
        List<String> tbBarbecue = Arrays.asList(
                "闪购 老地方烧烤(横琴店)", "香辣钉螺", "× 1", "¥32", "优惠后 ¥9.5",
                "打包费", "¥1", "配送费", "惊喜免配送费",
                "店铺活动/券", "-¥7", "闪购红包", "-¥15.5",
                "合计", "已优惠 ¥26.5 ¥10.5", "30元超级吃货卡 ¥2.9", "立即支付 ¥13.4");
        LivePriceQuoteParser.PlatformQuote tbQ = LivePriceQuoteParser.parseScreen(
                OrderAnalysis.TAOBAO_ELEME, "老地方烧烤(横琴店)", "香辣钉螺",
                tbBarbecue, Collections.emptyList(), List.of("188906"), "", 1000L);
        assertNotNull(tbQ);
        assertEquals(LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL, tbQ.kind);
        assertEquals(Long.valueOf(1050L), tbQ.finalTotalFen);
        assertEquals(Long.valueOf(100L), tbQ.packingFeeFen);
        assertEquals(Long.valueOf(0L), tbQ.deliveryFeeFen);

        // Real Taobao screenshot 4 vs Meituan screenshot 5: 西贡码头 芒果糯米饭
        List<String> tbMango = Arrays.asList(
                "闪购 西贡码头·越南餐厅(彩虹苑店)", "芒果糯米饭", "× 1", "¥42", "优惠后 ¥22.9",
                "打包费", "¥1", "配送费", "惊喜免配送费", "店铺活动/券", "-¥0.1", "闪购红包", "-¥19",
                "合计", "已优惠 ¥23 ¥23.9", "立即支付 ¥26.8");
        LivePriceQuoteParser.PlatformQuote tbMangoQ = LivePriceQuoteParser.parseScreen(
                OrderAnalysis.TAOBAO_ELEME, "西贡码头(彩虹苑店)", "芒果糯米饭",
                tbMango, Collections.emptyList(), List.of("188906"), "", 2000L);
        assertNotNull(tbMangoQ);
        assertEquals(Long.valueOf(2390L), tbMangoQ.finalTotalFen);

        List<String> mtMango = Arrays.asList(
                "西贡码头(彩虹苑店)", "芒果糯米饭", "优惠后 ¥24.9", "¥42", "x1",
                "商品原价", "¥42", "打包费", "¥1", "用户配送费", "免配送费",
                "美团红包", "-¥18", "商家代金券、满减", "-¥0.1",
                "¥24.9", "共减¥21.8", "立即支付");
        LivePriceQuoteParser.PlatformQuote mtMangoQ = LivePriceQuoteParser.parseScreen(
                OrderAnalysis.MEITUAN, "西贡码头·越南餐厅(彩虹苑店)", "芒果糯米饭",
                mtMango, Collections.emptyList(), List.of("11525"), "", 2000L);
        assertNotNull(mtMangoQ);
        assertEquals(LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL, mtMangoQ.kind);
        assertEquals(Long.valueOf(2490L), mtMangoQ.finalTotalFen);
        assertEquals(Long.valueOf(0L), mtMangoQ.deliveryFeeFen);
        assertTrue(LivePriceQuoteParser.merchantSimilarity("西贡码头·越南餐厅(彩虹苑店)", "西贡码头(彩虹苑店)") >= 0.85);
        assertEquals("老地方烧烤", LivePriceQuoteParser.searchKeywordForMerchant("购老地方烧烤(横琴店)"));
    }

    @Test public void neverFabricatesUnverifiedPromoDiscountsAndAuditsRealCheckoutExtraSavings() {
        // Sample checkout with follow reward (¥1) and membership card upgrade (¥6 - ¥2.9 = ¥3.1 net) -> ¥18.4.
        List<String> niuzaCheckout = Arrays.asList(
                "闪购 牛杂王(下村店)", "牛杂汤饭", "× 1", "¥30", "优惠后 ¥22",
                "打包费", "¥0.5", "配送费", "惊喜免配送费",
                "店铺活动/券", "关注可再领1元", "-¥1",
                "闪购红包", "购卡红包再减6元", "-¥7",
                "合计", "已优惠 ¥11.9 ¥22.5",
                "购卡后，本单爆涨立减13元", "红包再减6", "30元超级吃货卡", "本单立减 ¥5 -> 13", "¥2.9 ¥30",
                "立即支付 ¥22.5");
        LivePriceQuoteParser.PlatformQuote niuzaQ = LivePriceQuoteParser.parseScreen(
                OrderAnalysis.TAOBAO_ELEME, "牛杂王(下村店)", "牛杂汤饭",
                niuzaCheckout, Collections.emptyList(), Collections.emptyList(), "", 1000L);
        assertNotNull(niuzaQ);
        assertEquals(LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL, niuzaQ.kind);
        assertEquals(Long.valueOf(2250L), niuzaQ.finalTotalFen);
        assertEquals(Long.valueOf(1840L), niuzaQ.optimizedTotalFen);
        assertTrue(niuzaQ.extraOffersSummary.contains("关注再领¥1.00"));
        assertTrue(niuzaQ.extraOffersSummary.contains("净省¥3.10"));

        // Two-frame merged OCR with "y2.9" glyph and Meituan unchecked "点击使用15元红包".
        List<String> twoFrameMerged = Arrays.asList(
                "闪购 牛杂王(下村店)", "牛杂汤饭", "× 1", "¥30", "打包费", "y0.5", "惊喜免配送费",
                "店铺活动/券", "关注可再领1元-¥1>", "闪购红包", "购卡红包再减6元-¥7>",
                "合计", "已优惠 ¥11.9", "¥23.5", "购卡后,本单爆涨立减13元", "30元超级吃货卡", "立即支付¥23.5",
                "30元超级吃货卡", "本单立减¥513", "无门槛", "y2.9", "爆红包 可爆涨", "备注", "餐具");
        CheckoutOfferAnalyzer.AuditResult twoFrameAudit = CheckoutOfferAnalyzer.analyze(
                OrderAnalysis.TAOBAO_ELEME, 2350L, 2350L, twoFrameMerged);
        assertEquals(1940L, twoFrameAudit.optimizedCheckoutFen);
        assertEquals(410L, twoFrameAudit.totalExtraNetSaveFen);

        List<String> mtPreCouponLines = Arrays.asList(
                "牛杂王(横琴店)", "牛杂汤饭", "¥38", "x1", "商品原价", "打包费", "¥1",
                "用户配送费", "¥0.7", "待使用", "15元红包", "美团红包",
                "¥38.7", "共减¥5", "券前", "立即支付", "点击使用15元红包");
        LivePriceQuoteParser.PlatformQuote mtPreQ = LivePriceQuoteParser.parseScreen(
                OrderAnalysis.MEITUAN, "牛杂王(下村店)", "牛杂汤饭",
                mtPreCouponLines, Collections.emptyList(), List.of("11525"), "", 2000L);
        assertNotNull(mtPreQ);
        assertEquals(Long.valueOf(3870L), mtPreQ.finalTotalFen);
        assertEquals(Long.valueOf(2370L), mtPreQ.optimizedTotalFen);
        assertTrue(mtPreQ.extraOffersSummary.contains("¥15.00"));

        // Non-checkout menu quotes and unverified vouchers should not produce a guessed discounted total.
        String raw = "来源：淘宝闪购\n商家：牛杂王(下村店)\n订单号：CURRENT01\n日期：2026-12-13\n状态：已送达\n"
                + "菜名：牛杂汤饭 数量：1\n订单实付：22.50";
        OrderAnalysis.Report rep = OrderAnalysis.analyze(Collections.singletonList(
                new OrderAnalysis.Capture("cur", raw, OrderAnalysis.TAOBAO_ELEME)));
        List<PromoCodeCatalog.PromoEntry> promos = new ArrayList<>();
        for (PromoCodeCatalog.PromoEntry p : PromoCodeCatalog.defaultEntries()) {
            if ("11525".equals(p.code)) {
                promos.add(p.withVoucher(new PromoCodeCatalog.ClaimedVoucher(2800L, 1300L, true, true, 5000L, "28-13券")));
            } else if ("188906".equals(p.code)) {
                promos.add(p.withVoucher(new PromoCodeCatalog.ClaimedVoucher(0L, 700L, true, true, 5000L, "老地方烧烤 7元店铺红包")));
            }
        }
        LivePriceQuoteParser.PlatformQuote unverifiedMenuQuote = new LivePriceQuoteParser.PlatformQuote(
                "q-mt-menu", OrderAnalysis.MEITUAN, "牛杂王(下村店)", "牛杂汤饭", "",
                LivePriceQuoteParser.QuoteKind.STORE_LISTED, 3000L, 0L, 0L, null, 3000L,
                List.of("11525"), 6000L, "未进结算页");

        PriceCompareEngine.ComparisonCard card = PriceCompareEngine.compareReport(
                rep, Arrays.asList(niuzaQ, unverifiedMenuQuote), promos, Collections.emptyMap()).get(0);
        // Meituan did not reach CHECKOUT_FINAL, so its price stays null.
        assertNull(card.meituanOption.totalFen);
        assertEquals(PriceCompareEngine.OptionStatus.NEEDS_LIVE_CHECK, card.meituanOption.status);
        // Taobao reflects real checkout ¥22.5 -> verified on-screen offers -> ¥18.4 (saving ¥4.1)!
        assertEquals(Long.valueOf(2250L), card.taobaoOption.rawCheckoutFen);
        assertEquals(Long.valueOf(1840L), card.taobaoOption.totalFen);
        assertEquals(Long.valueOf(1840L), card.bestTotalFen);
        assertEquals(410L, card.savingsFen);

        // 3. ReceiptRows must NOT pick spec line "大份,咸甜" as dish name on Meituan checkout!
        List<ReceiptRows.Label> mtCheckoutBoxes = Arrays.asList(
                new ReceiptRows.Label("鸡柳大人(庞都广场店)", 60, 1020, 480, 1070),
                new ReceiptRows.Label("鸡柳+薯条+山药片", 230, 1110, 620, 1165),
                new ReceiptRows.Label("优惠后 ¥14.88", 850, 1115, 1120, 1165),
                new ReceiptRows.Label("大份,咸甜", 230, 1185, 420, 1230),
                new ReceiptRows.Label("x1", 230, 1245, 290, 1285));
        ReceiptRows.CheckoutSnapshot snap = ReceiptRows.extractCheckoutHeaderAndDish(mtCheckoutBoxes, 1200);
        assertEquals("鸡柳大人(庞都广场店)", snap.merchant);
        assertEquals("鸡柳+薯条+山药片", snap.dishName);
    }

    @Test public void positionedSearchCardExtractsMeituanDishPriceBelowMatchingColumn() {
        // Matches real Meituan search results screenshot (mt_2760.png) with top search bar echo + ¥15 ¥32 + neighboring ¥2760 glitch
        List<ReceiptRows.Label> rows = Arrays.asList(
                new ReceiptRows.Label("老地方烧烤 香辣钉打螺", 130, 170, 820, 230),
                new ReceiptRows.Label("老地方烧烤(横琴长隆店)", 280, 540, 780, 600),
                new ReceiptRows.Label("免配送费", 740, 620, 900, 665),
                new ReceiptRows.Label("香辣钉螺", 290, 1065, 430, 1110),
                new ReceiptRows.Label("【食安无忧】招", 545, 1065, 760, 1110),
                new ReceiptRows.Label("【超低价】一人", 800, 1065, 1020, 1110),
                new ReceiptRows.Label("¥15 ¥32", 290, 1125, 435, 1175),
                new ReceiptRows.Label("¥2760", 545, 1125, 690, 1175),
                new ReceiptRows.Label("¥39.8 ¥63.8", 800, 1125, 1000, 1175));
        LivePriceQuoteParser.PlatformQuote q = LivePriceQuoteParser.parsePositionedSearchOrStore(
                OrderAnalysis.MEITUAN, "老地方烧烤(横琴店)", "香辣钉打螺",
                rows, 1200, List.of("11525"), "", 8000L);
        assertNotNull(q);
        assertEquals(OrderAnalysis.MEITUAN, q.platform);
        assertEquals(LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL, q.kind);
        assertEquals(Long.valueOf(1500L), q.finalTotalFen);
        assertEquals(Long.valueOf(0L), q.deliveryFeeFen);
    }

    @Test public void multiDishOrderAlwaysTakesFirstDishThumbnailAsCardIcon() {
        // 1. ReceiptRows.locateDishThumbnails preserves strict top-to-bottom order for multi-dish orders
        List<ReceiptRows.Label> multiDishBoxes = Arrays.asList(
                new ReceiptRows.Label("老地方烧烤(横琴店)", 60, 420, 480, 470),
                new ReceiptRows.Label("烤羊肉串", 230, 520, 430, 570),
                new ReceiptRows.Label("¥15", 980, 525, 1110, 570),
                new ReceiptRows.Label("x1", 230, 585, 290, 625),
                new ReceiptRows.Label("香辣钉螺", 230, 720, 450, 770),
                new ReceiptRows.Label("¥32", 980, 725, 1110, 770),
                new ReceiptRows.Label("x1", 230, 785, 290, 825),
                new ReceiptRows.Label("共2件", 230, 860, 340, 900),
                new ReceiptRows.Label("¥47", 980, 860, 1110, 900));
        List<ReceiptRows.DishRegion> regions = ReceiptRows.locateDishThumbnails(multiDishBoxes, 1200, 2600);
        assertEquals(2, regions.size());
        assertEquals("烤羊肉串", regions.get(0).name);
        assertEquals("香辣钉螺", regions.get(1).name);

        // Multi-dish orders keep the first dish thumbnail even if a later dish costs more.
        String multiOrder = "来源：美团\n商家：老地方烧烤(横琴店)\n订单号：MULTI2026121301\n日期：2026-12-13\n状态：已送达\n"
                + "菜名：烤羊肉串 数量：1 单品实付：15.00\n"
                + "菜名：香辣钉螺 数量：1 单品实付：32.00\n"
                + "订单实付：47.00";
        OrderAnalysis.Report rep = OrderAnalysis.analyze(Collections.singletonList(
                new OrderAnalysis.Capture("multi-1", multiOrder, OrderAnalysis.MEITUAN)));
        Map<String, String> dishImgs = new LinkedHashMap<>();
        dishImgs.put("dish:烤羊肉串", "/local/first_dish_lamb.jpg");
        dishImgs.put("dish:香辣钉螺", "/local/second_dish_snail.jpg");

        PriceCompareEngine.ComparisonCard card = PriceCompareEngine.compareReport(
                rep, Collections.emptyList(), PromoCodeCatalog.defaultEntries(), dishImgs).get(0);
        assertEquals("/local/first_dish_lamb.jpg", card.dishImagePath);
        assertTrue(card.dishName.contains("等2件"));
    }

    @Test public void storeSearchFindsAndDeduplicatesHistoricalComparisonResults() {
        String r1 = "来源：淘宝闪购\n商家：牛杂王(下村店)\n订单号：HIST001\n日期：2026-12-13\n状态：已送达\n菜名：牛杂汤饭 数量：1\n订单实付：23.50";
        String r2 = "来源：美团\n商家：牛杂王(下村店)\n订单号：HIST002\n日期：2026-12-12\n状态：已送达\n菜名：牛杂汤饭 数量：1\n订单实付：28.00";
        String r3 = "来源：淘宝闪购\n商家：西贡码头·越南餐厅(彩虹苑店)\n订单号：HIST003\n日期：2026-12-13\n状态：已送达\n菜名：芒果糯米饭 数量：1\n订单实付：23.90";
        OrderAnalysis.Report rep = OrderAnalysis.analyze(Arrays.asList(
                new OrderAnalysis.Capture("c1", r1, OrderAnalysis.TAOBAO_ELEME),
                new OrderAnalysis.Capture("c2", r2, OrderAnalysis.MEITUAN),
                new OrderAnalysis.Capture("c3", r3, OrderAnalysis.TAOBAO_ELEME)));
        List<LivePriceQuoteParser.PlatformQuote> quotes = Collections.singletonList(
                new LivePriceQuoteParser.PlatformQuote("q1", OrderAnalysis.TAOBAO_ELEME, "牛杂王(下村店)",
                        "牛杂汤饭", "/local/niuza.jpg", LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL,
                        3000L, 0L, 50L, 700L, 2350L, 1940L, "关注再领¥1.00", Collections.emptyList(),
                        Collections.emptyList(), 5000L, "结算页实测"));
        List<PriceCompareEngine.ComparisonCard> all = PriceCompareEngine.compareReport(
                rep, quotes, PromoCodeCatalog.defaultEntries(), Collections.emptyMap());

        List<PriceCompareEngine.ComparisonCard> niuzaHits = PriceCompareEngine.searchCards(all, "牛杂王");
        assertEquals(1, niuzaHits.size());
        assertEquals("牛杂王(下村店)", niuzaHits.get(0).merchant);
        assertEquals(Long.valueOf(1940L), niuzaHits.get(0).bestTotalFen);
        assertEquals("/local/niuza.jpg", niuzaHits.get(0).dishImagePath);

        List<PriceCompareEngine.ComparisonCard> saigonHits = PriceCompareEngine.searchCards(all, "西贡");
        assertEquals(1, saigonHits.size());
        assertTrue(saigonHits.get(0).merchant.contains("西贡码头"));

        assertTrue(PriceCompareEngine.searchCards(all, "不存在的门店XYZ").isEmpty());
    }
}
