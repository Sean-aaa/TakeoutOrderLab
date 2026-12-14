package com.orderlab.takeout;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class ReceiptRowsTest {
    private static ReceiptRows.Label at(String text, int x, int y, int width, int height) {
        return new ReceiptRows.Label(text, x, y, x + width, y + height);
    }
    private static List<String> rows(ReceiptRows.Label... values) {
        return ReceiptRows.enrich(Arrays.asList(values), 1080);
    }
    private static List<ReceiptRows.Label> taobao() {
        return new ArrayList<>(Arrays.asList(
            at("示例饭馆", 230, 80, 350, 40),
            at("【烧烤】不辣", 240, 200, 330, 40), at("×1", 240, 250, 60, 32), at("¥0", 950, 200, 90, 36),
            at("【超值套餐】两荤两素随心选+米饭", 240, 400, 500, 70),
            at("实付 ¥22.8", 820, 402, 220, 36), at("¥38.8", 920, 448, 120, 30),
            at("1/西红柿炒鸡蛋/锅包肉", 240, 480, 490, 34),
            at("土豆炖鸡腿/炝炒小油菜", 240, 520, 490, 34), at("×1", 240, 575, 60, 34),
            at("打包费", 50, 750, 170, 36), at("¥1", 970, 750, 70, 36),
            at("配送费", 50, 810, 170, 36), at("实付¥0.8", 850, 810, 190, 36), at("¥3.9", 940, 854, 100, 30),
            at("价格明细", 50, 960, 190, 36), at("实付 ¥24.6", 820, 960, 220, 36)));
    }
    private static long dishes(List<String> rows) { return rows.stream().filter(s -> s.startsWith("菜名：")).count(); }

    @Test public void taobaoPackageUsesOwnPaidRowNotOriginalDeliveryOrOrderTotal() {
        List<String> result = ReceiptRows.enrich(taobao(), 1080);
        assertEquals(1, dishes(result));
        assertTrue(result.contains("菜名：【超值套餐】两荤两素随心选+米饭 数量：1 单品实付：22.80"));
        assertTrue(result.contains("配送费：0.80")); assertTrue(result.contains("打包费：1.00"));
        assertTrue(result.contains("订单实付：24.60"));
        assertFalse(result.toString().contains("38.80")); assertFalse(result.toString().contains("3.90"));
    }
    @Test public void comboChoicesAreAnIndependentUnpricedNoteNotFourAdditionalDishes() {
        List<String> result = ReceiptRows.enrich(taobao(), 1080);
        assertEquals(1, dishes(result));
        String note = result.stream().filter(s -> s.startsWith("套餐选项（")).findFirst().orElse("");
        assertTrue(note.contains("西红柿炒鸡蛋")); assertTrue(note.contains("炝炒小油菜"));
        assertFalse(note.contains("实付")); assertFalse(note.contains("不辣"));
    }
    @Test public void packingHelpIconKeepsTheFeeAmountOnItsOwnRow() {
        assertTrue(rows(at("打包费 ⓘ ¥1", 50, 750, 980, 55)).contains("打包费：1.00"));
        assertTrue(rows(at("打包费 ?", 50, 750, 185, 60), at("¥1", 970, 769, 70, 20)).contains("打包费：1.00"));
        assertFalse(rows(at("打包费 ?", 50, 750, 185, 60), at("¥1", 970, 813, 70, 20)).contains("打包费：1.00"));
        assertFalse(rows(at("打包费 促销 ¥1", 50, 750, 980, 55)).contains("打包费：1.00"));
    }
    @Test public void meituanCurrencyAndQuantityGlyphsAreJoinedOnlyOnTheirActualRows() {
        List<String> result = rows(
            at("香辣鸡腿饭", 258, 1748, 450, 40), at("¥", 960, 1748, 20, 40), at("18.5", 988, 1748, 60, 40),
            at("正常份", 258, 1800, 150, 32), at("×", 258, 1850, 20, 32), at("1", 285, 1850, 20, 32),
            at("番茄牛肉面", 258, 1949, 450, 40), at("¥", 960, 1949, 20, 40), at("22", 988, 1949, 60, 40),
            at("不加葱", 258, 2000, 150, 32), at("×", 258, 2051, 20, 32), at("1", 285, 2051, 20, 32),
            at("配送费", 50, 2120, 170, 36), at("¥", 960, 2120, 20, 36), at("2", 988, 2120, 60, 36));
        assertEquals(2, dishes(result));
        assertTrue(result.contains("菜名：香辣鸡腿饭 数量：1 明细价：18.50"));
        assertTrue(result.contains("菜名：番茄牛肉面 数量：1 明细价：22.00"));
        assertTrue(result.contains("配送费：2.00")); assertFalse(result.toString().contains("单品实付"));
    }
    @Test public void measuredWideMeituanTitleStillSeparatesRightAlignedPrice() {
        List<String> result = ReceiptRows.enrich(Arrays.asList(
            new ReceiptRows.Label("香辣鸡腿饭", 258, 1748, 1014, 1790),
            new ReceiptRows.Label("¥", 1040, 1748, 1061, 1790),
            new ReceiptRows.Label("18.5", 1069, 1748, 1170, 1790),
            new ReceiptRows.Label("正常份", 258, 1800, 500, 1832),
            new ReceiptRows.Label("×", 258, 1850, 280, 1882),
            new ReceiptRows.Label("1", 290, 1850, 310, 1882),
            new ReceiptRows.Label("番茄牛肉面", 258, 1949, 1014, 1991),
            new ReceiptRows.Label("¥", 1040, 1949, 1061, 1991),
            new ReceiptRows.Label("22", 1069, 1949, 1170, 1991),
            new ReceiptRows.Label("×", 258, 2051, 280, 2083),
            new ReceiptRows.Label("1", 290, 2051, 310, 2083)), 1200);
        assertEquals(2, dishes(result));
        assertTrue(result.contains("菜名：香辣鸡腿饭 数量：1 明细价：18.50"));
        assertTrue(result.contains("菜名：番茄牛肉面 数量：1 明细价：22.00"));
        assertFalse(result.toString().contains("单品实付"));
    }
    @Test public void splitPaidMarkerBindsItsOwnCurrencyAndValue() {
        List<String> result = rows(at("鸡腿饭", 240, 100, 400, 40), at("实付", 780, 100, 70, 40),
            at("¥", 870, 100, 20, 40), at("18.8", 900, 100, 130, 40), at("×1", 240, 170, 60, 32));
        assertTrue(result.contains("菜名：鸡腿饭 数量：1 单品实付：18.80"));
    }
    @Test public void wholeOrderPaidOnDifferentBaselineNeverBecomesTheDishPrice() {
        List<String> result = rows(at("鸡腿饭", 240, 100, 400, 40), at("×1", 240, 170, 60, 32),
            at("价格明细", 50, 600, 190, 36), at("实付 ¥30.5", 820, 600, 220, 36));
        assertEquals(0, dishes(result)); assertTrue(result.contains("订单实付：30.50"));
    }
    @Test public void financialRowsAreNotProductsEvenWithQuantityNearby() {
        List<String> result = rows(at("配送费", 240, 100, 150, 40), at("实付¥0.8", 850, 100, 190, 40), at("×1", 240, 160, 60, 32));
        assertEquals(0, dishes(result)); assertTrue(result.contains("配送费：0.80"));
    }
    @Test public void twoUnmarkedAmountsOnOneTitleBaselineAreAmbiguous() {
        List<String> result = rows(at("鸡腿饭", 240, 100, 400, 40), at("¥18", 770, 100, 100, 40),
            at("¥28", 930, 100, 110, 40), at("×1", 240, 170, 60, 32));
        assertEquals(0, dishes(result));
    }
    @Test public void explicitlyPaidPriceHasPriorityOverAnUnmarkedPrice() {
        List<String> result = rows(at("鸡腿饭", 240, 100, 400, 40), at("实付¥18", 760, 100, 140, 40),
            at("¥28", 930, 100, 110, 40), at("×1", 240, 170, 60, 32));
        assertTrue(result.contains("菜名：鸡腿饭 数量：1 单品实付：18.00")); assertFalse(result.toString().contains("28.00"));
    }
    @Test public void mergedRightColumnRetainsOnlyTheExplicitlyPaidAmount() {
        List<String> result = rows(at("鸡腿饭", 240, 100, 400, 40), at("实付 ¥22.8 ¥38.8", 800, 100, 240, 70),
            at("×1", 240, 200, 60, 32), at("配送费", 50, 300, 170, 36),
            at("实付 ¥0.8 ¥3.9", 820, 300, 220, 65));
        assertTrue(result.contains("菜名：鸡腿饭 数量：1 单品实付：22.80"));
        assertTrue(result.contains("配送费：0.80"));
        assertFalse(result.toString().contains("38.80")); assertFalse(result.toString().contains("3.90"));
    }
    @Test public void mergedPriceWithoutExplicitPaidMarkerIsNotPromotedToPaid() {
        List<String> result = rows(at("鸡腿饭", 240, 100, 400, 40), at("¥22.8 ¥38.8", 800, 100, 240, 70), at("×1", 240, 200, 60, 32));
        assertEquals(0, dishes(result));
    }
    @Test public void signedOrMultipleConfirmedMergedAmountsStayAmbiguous() {
        assertEquals(0, dishes(rows(at("鸡腿饭", 240, 100, 400, 40), at("实付¥22.8 ¥-38.8", 800, 100, 240, 70), at("×1", 240, 200, 60, 32))));
        assertEquals(0, dishes(rows(at("鸡腿饭", 240, 100, 400, 40), at("实付¥22.8 实付¥38.8", 800, 100, 240, 70), at("×1", 240, 200, 60, 32))));
    }
    @Test public void plusConnectedPackageContinuationCannotBecomeRiceAtTheGrayOriginalPrice() {
        List<String> result = rows(at("【超值套餐】两荤两素随心选+", 240, 400, 500, 40),
            at("米饭", 240, 444, 120, 40), at("实付 ¥22.8", 820, 400, 220, 36), at("¥38.8", 920, 448, 120, 30),
            at("1/西红柿炒鸡蛋/锅包肉", 240, 490, 490, 34), at("×1", 240, 560, 60, 34));
        assertEquals(1, dishes(result));
        assertTrue(result.contains("菜名：【超值套餐】两荤两素随心选+米饭 数量：1 单品实付：22.80"));
        assertFalse(result.toString().contains("明细价：38.80"));
    }
    @Test public void continuationIsNotMergedAcrossColumnsOrAnIndependentConfirmedDish() {
        List<String> otherColumn = rows(at("【超值套餐】两荤两素随心选+", 240, 400, 500, 40),
            at("米饭", 340, 444, 120, 40), at("实付 ¥22.8", 820, 400, 220, 36), at("×1", 240, 560, 60, 34));
        assertFalse(otherColumn.toString().contains("随心选+米饭"));
        List<String> ownPrice = rows(at("【超值套餐】两荤两素随心选+", 240, 400, 500, 40),
            at("米饭", 240, 444, 120, 40), at("实付 ¥22.8", 820, 400, 220, 36),
            at("实付 ¥2", 920, 444, 120, 30), at("×1", 240, 500, 60, 34));
        assertFalse(ownPrice.toString().contains("随心选+米饭"));
        assertTrue(ownPrice.contains("菜名：米饭 数量：1 单品实付：2.00"));
    }
    @Test public void titleAndPriceWithoutQuantityDoNotQualifyAsAReceiptItem() {
        assertEquals(0, dishes(rows(at("鸡腿饭", 240, 100, 400, 40), at("实付¥18", 850, 100, 190, 40))));
    }
    @Test public void aQuantityBelowFeesCannotCompleteAnEarlierTitle() {
        List<String> result = rows(at("鸡腿饭", 240, 100, 400, 40), at("实付¥18", 850, 100, 190, 40),
            at("配送费", 50, 150, 170, 36), at("¥2", 970, 150, 70, 36), at("×1", 240, 200, 60, 32));
        assertEquals(0, dishes(result));
    }
    @Test public void conflictingQuantitiesDoNotChooseOneByTraversalOrder() {
        List<String> result = rows(at("鸡腿饭", 240, 100, 400, 40), at("实付¥18", 850, 100, 190, 40),
            at("×1", 240, 170, 60, 32), at("×2", 240, 220, 60, 32));
        assertEquals(0, dishes(result));
    }
    @Test public void twoCompetingTitlesOnOnePriceRowAreNotGuessed() {
        List<String> result = rows(at("鸡腿饭", 180, 100, 300, 40), at("牛肉饭", 490, 100, 230, 40),
            at("实付¥18", 850, 100, 190, 40), at("×1", 240, 170, 60, 32));
        assertEquals(0, dishes(result));
    }
    @Test public void condimentOptionsAndMerchantHeadersAreNotPricedDishes() {
        List<String> result = rows(at("【烧烤】不辣", 240, 100, 400, 40), at("¥0", 950, 100, 90, 40), at("×1", 240, 170, 60, 32),
            at("示例饭馆(大学店)", 240, 300, 400, 40), at("¥18", 930, 300, 110, 40), at("×1", 240, 370, 60, 32));
        assertEquals(0, dishes(result));
    }
    @Test public void invalidRectanglesAndSyntheticPhoneOrAddressRowsAreIgnored() {
        List<String> result = rows(new ReceiptRows.Label("鸡腿饭", 400, 100, 200, 140),
            at("13800138000", 240, 100, 400, 40), at("收货地址302室", 240, 200, 400, 40),
            at("实付¥18", 850, 100, 190, 40), at("×1", 240, 170, 60, 32));
        assertTrue(result.isEmpty()); assertTrue(ReceiptRows.enrich(null, 1080).isEmpty());
        assertTrue(ReceiptRows.enrich(taobao(), 0).isEmpty());
    }
    @Test public void repeatedSamePositionAccessibilityNodesDoNotDuplicateTheDish() {
        List<ReceiptRows.Label> fixture = taobao(); fixture.addAll(new ArrayList<>(fixture));
        assertEquals(1, dishes(ReceiptRows.enrich(fixture, 1080)));
    }
    @Test public void layoutRulesScaleWithViewportRatherThanSpecificPhonePixels() {
        List<ReceiptRows.Label> small = new ArrayList<>();
        for (ReceiptRows.Label label : taobao()) small.add(new ReceiptRows.Label(label.text, label.left / 2, label.top / 2, label.right / 2, label.bottom / 2));
        assertTrue(ReceiptRows.enrich(small, 540).contains("菜名：【超值套餐】两荤两素随心选+米饭 数量：1 单品实付：22.80"));
    }
    @Test public void rawGiantCombinedAccessibilityNodeIsNotAssignedInventedGeometry() {
        assertTrue(rows(at("鸡腿饭 ×1 实付¥18 配送费¥2", 0, 100, 1080, 300)).isEmpty());
    }
    @Test public void currencyAndQuantitySymbolsOnDifferentBaselinesAreNotJoined() {
        List<String> result = rows(at("鸡腿饭", 240, 100, 400, 40), at("¥", 950, 100, 20, 40), at("18", 980, 160, 60, 40),
            at("×", 240, 200, 20, 32), at("1", 270, 250, 20, 32));
        assertEquals(0, dishes(result));
    }
    @Test public void malformedDecimalAndNegativeAmountDoNotBecomePositivePrices() {
        assertEquals(0, dishes(rows(at("鸡腿饭", 240, 100, 400, 40), at("实付¥18.888", 820, 100, 220, 40), at("×1", 240, 170, 60, 32))));
        assertEquals(0, dishes(rows(at("鸡腿饭", 240, 100, 400, 40), at("实付¥-18", 820, 100, 220, 40), at("×1", 240, 170, 60, 32))));
    }
    @Test public void horizontalOrderTimeOrderIdAndMerchantHeaderAreExtractedEvenWithBaselineJitter() {
        List<ReceiptRows.Label> snapshot = taobao();
        // Right-column date sits 2px higher than left label so naive top-sort puts date BEFORE label.
        snapshot.add(at("2026-10-12 12:34:56", 560, 1198, 460, 36));
        snapshot.add(at("下单时间", 50, 1200, 180, 36));
        snapshot.add(at("订单编号", 50, 1260, 180, 36));
        snapshot.add(at("202610129876543210 复制", 480, 1258, 540, 36));
        List<String> enriched = ReceiptRows.enrich(snapshot, 1080);
        assertTrue(enriched.contains("商家名称：示例饭馆"));
        assertTrue(enriched.contains("下单时间：2026-10-12"));
        assertTrue(enriched.contains("订单编号：202610129876543210"));
    }
    @Test public void dishThumbnailRegionIsLocatedDirectlyLeftOfDishTitle() {
        List<ReceiptRows.DishRegion> regions = ReceiptRows.locateDishThumbnails(taobao(), 1080, 2400);
        assertEquals(1, regions.size());
        ReceiptRows.DishRegion region = regions.get(0);
        assertEquals("【超值套餐】两荤两素随心选+米饭", region.name);
        assertTrue(region.left >= 0 && region.right < 240);
        assertTrue(region.right - region.left >= 100);
        assertTrue(region.top <= 400 && region.bottom > 400);
    }
    @Test public void checkoutHeaderAndDishAreExtractedFromRealTaobaoCheckoutLayout() {
        List<ReceiptRows.Label> checkout = Arrays.asList(
                at("外卖到家", 140, 260, 180, 48),
                at("闪购 西贡码头·越南餐厅(彩虹苑店)", 48, 1060, 680, 50),
                at("芒果糯米饭", 220, 1180, 260, 46),
                at("× 1", 220, 1245, 70, 34),
                at("¥42", 970, 1180, 90, 44),
                at("优惠后 ¥29.9", 830, 1240, 230, 40),
                at("打包费", 48, 1410, 130, 40), at("¥1", 1000, 1410, 60, 40),
                at("合计", 48, 1830, 110, 44), at("已优惠 ¥16 ¥30.9", 680, 1830, 380, 48));
        ReceiptRows.CheckoutSnapshot snap = ReceiptRows.extractCheckoutHeaderAndDish(checkout, 1080);
        assertEquals("西贡码头·越南餐厅(彩虹苑店)", snap.merchant);
        assertEquals("芒果糯米饭", snap.dishName);
    }
}
