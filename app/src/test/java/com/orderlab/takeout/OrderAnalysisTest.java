package com.orderlab.takeout;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class OrderAnalysisTest {
    private static String text(String source, String merchant, String id, String items) {
        return "来源：" + source + "\n商家：" + merchant + "\n订单号：" + id + "\n日期：2026-12-08\n状态：已完成\n" + items;
    }
    private static OrderAnalysis.Report one(String body) {
        return OrderAnalysis.analyze(Collections.singletonList(new OrderAnalysis.Capture("one", body)));
    }
    private static String standard(String items) { return text("美团", "示例饭馆", "1234567890", items); }

    @Test public void explicitPaidQuantityAggregatesRowTotalAndKeepsFeesSeparate() {
        OrderAnalysis.Report result = one(standard("菜名：宫保鸡丁 数量：2 单品实付：36.00\n订单实付：42.00\n配送费：4.00\n包装费：2.00"));
        assertEquals(1, result.itemSummaries.size());
        OrderAnalysis.ItemSummary item = result.itemSummaries.get(0);
        assertEquals(2, item.quantity); assertEquals(3600, item.totalPaidFen);
        assertEquals(1800, item.averageUnitPriceFen); assertEquals(1, item.orderCount);
        assertEquals(Long.valueOf(4200), result.orders.get(0).orderPaidFen);
        assertEquals(Long.valueOf(400), result.orders.get(0).deliveryFeeFen);
    }
    @Test public void recentItemWithoutPriceRemainsButIsNotSummarized() {
        OrderAnalysis.Report result = one(standard("菜名：米饭 数量：1 明细价格未显示\n订单实付：20.00"));
        assertEquals("米饭", result.orders.get(0).items.get(0).name);
        assertNull(result.orders.get(0).items.get(0).paidFen);
        assertTrue(result.itemSummaries.isEmpty()); assertEquals(1, result.reviewCount);
    }
    @Test public void orderTotalIsNeverAssignedToDish() {
        OrderAnalysis.Report result = one(standard("菜名：鸡腿饭 数量：1\n实付：23.50\n配送费：3.50"));
        assertEquals(1, result.orders.get(0).items.size());
        assertNull(result.orders.get(0).items.get(0).paidFen); assertTrue(result.itemSummaries.isEmpty());
    }
    @Test public void safeSingleDishRowIsAccepted() {
        OrderAnalysis.Report result = one(standard("鸡腿饭 ×1 ￥18.50\n订单实付：21.50\n配送费：3.00"));
        assertEquals(1850, result.itemSummaries.get(0).totalPaidFen);
        assertEquals("单菜单数量明细价", result.orders.get(0).items.get(0).priceBasis);
    }
    @Test public void multipleQuantityUnlabelledPriceIsAmbiguous() {
        OrderAnalysis.Report result = one(standard("鸡腿饭 ×2 ￥18.50"));
        assertTrue(result.itemSummaries.isEmpty()); assertTrue(result.orders.get(0).needsReview);
    }
    @Test public void twoPricesOrOriginalPriceCannotMasqueradeAsPaid() {
        assertTrue(one(standard("鸡腿饭 ×1 原价 ￥25.00 ￥18.00")).itemSummaries.isEmpty());
        assertTrue(one(standard("鸡腿饭 ×1 单价 ￥18.00")).itemSummaries.isEmpty());
    }
    @Test public void explicitPaidCanDisambiguateOriginalPrice() {
        OrderAnalysis.Report result = one(standard("菜名：鸡腿饭 数量：1 原价￥25.00 单品实付：18.00"));
        assertEquals(1800, result.itemSummaries.get(0).totalPaidFen);
    }
    @Test public void discountConflictInGenericDetailNeedsReview() {
        OrderAnalysis.Report result = one(standard("鸡腿饭 ×1 ￥18.00\n订单实付：17.00\n配送费：2.00"));
        assertTrue(result.itemSummaries.isEmpty()); assertNull(result.orders.get(0).items.get(0).paidFen);
    }
    @Test public void contiguousExplicitFieldsCanBeRead() {
        OrderAnalysis.Report result = one(standard("菜名：宫保鸡丁\n数量：2\n单品实付：36.00"));
        assertEquals(3600, result.itemSummaries.get(0).totalPaidFen);
        assertEquals(2, result.itemSummaries.get(0).quantity);
    }
    @Test public void contiguousSingleDishTripleCanBeRead() {
        assertEquals(1800, one(standard("鸡腿饭\n×1\n￥18.00")).itemSummaries.get(0).totalPaidFen);
    }
    @Test public void shiftedLinesAreNotPaired() {
        OrderAnalysis.Report result = one(standard("鸡腿饭\n牛肉饭\n￥18.00\n×1\n配送费：2.00"));
        assertTrue(result.itemSummaries.isEmpty());
    }
    @Test public void adjacentCapturesNeverSupplyEachOthersMissingFields() {
        OrderAnalysis.Report result = OrderAnalysis.analyze(Arrays.asList(
                new OrderAnalysis.Capture("a", standard("菜名：鸡腿饭 数量：1")),
                new OrderAnalysis.Capture("b", "￥18.00\n×1")));
        assertEquals(2, result.orders.size()); assertTrue(result.itemSummaries.isEmpty()); assertEquals(0, result.duplicateCount);
    }
    @Test public void taobaoAndElemeDuplicateIsOneOrderAndOnePayment() {
        OrderAnalysis.Report result = OrderAnalysis.analyze(Arrays.asList(
                new OrderAnalysis.Capture("a", text("淘宝闪购", "同一家店", "1234567890", "菜名：鸡腿饭 数量：1 单品实付：18.00")),
                new OrderAnalysis.Capture("b", text("饿了么", "同一家店", "1234567890", "菜名：鸡腿饭 数量：1 单品实付：18.00"))));
        assertEquals(1, result.orders.size()); assertEquals(1, result.duplicateCount);
        assertEquals(2, result.orders.get(0).captureIds.size()); assertEquals(1800, result.itemSummaries.get(0).totalPaidFen);
        assertEquals(OrderAnalysis.TAOBAO_ELEME, result.orders.get(0).source);
    }
    @Test public void differentMerchantOrDifferentBrandNeverAutomaticallyDeduplicates() {
        OrderAnalysis.Report result = OrderAnalysis.analyze(Arrays.asList(
                new OrderAnalysis.Capture("a", text("美团", "A饭馆", "1234567890", "鸡腿饭 ×1 ￥18.00")),
                new OrderAnalysis.Capture("b", text("美团", "B饭馆", "1234567890", "鸡腿饭 ×1 ￥18.00")),
                new OrderAnalysis.Capture("c", text("淘宝闪购", "A饭馆", "1234567890", "鸡腿饭 ×1 ￥18.00"))));
        assertEquals(3, result.orders.size()); assertEquals(0, result.duplicateCount); assertEquals(3, result.itemSummaries.size());
    }
    @Test public void reorderedExactDuplicateItemsDoNotDoubleCount() {
        String a = "菜名：鸡腿饭 数量：1 单品实付：18.00\n菜名：米饭 数量：1 单品实付：2.00";
        String b = "菜名：米饭 数量：1 单品实付：2.00\n菜名：鸡腿饭 数量：1 单品实付：18.00";
        OrderAnalysis.Report result = OrderAnalysis.analyze(Arrays.asList(new OrderAnalysis.Capture("a", standard(a)), new OrderAnalysis.Capture("b", standard(b))));
        assertEquals(1, result.orders.size()); assertEquals(2, result.itemSummaries.size()); assertEquals(0, result.reviewCount);
    }
    @Test public void conflictingSameOrderPricesAreExcludedRatherThanAveraged() {
        OrderAnalysis.Report result = OrderAnalysis.analyze(Arrays.asList(
                new OrderAnalysis.Capture("a", standard("菜名：鸡腿饭 数量：1 单品实付：18.00")),
                new OrderAnalysis.Capture("b", standard("菜名：鸡腿饭 数量：1 单品实付：28.00"))));
        assertEquals(1, result.orders.size()); assertTrue(result.itemSummaries.isEmpty()); assertTrue(result.orders.get(0).needsReview);
    }
    @Test public void partialScrollScreenshotsDoNotUnionItemRows() {
        OrderAnalysis.Report result = OrderAnalysis.analyze(Arrays.asList(
                new OrderAnalysis.Capture("a", standard("菜名：鸡腿饭 数量：1 单品实付：18.00")),
                new OrderAnalysis.Capture("b", standard("菜名：米饭 数量：1 单品实付：2.00"))));
        assertTrue(result.itemSummaries.isEmpty()); assertEquals(1, result.orders.get(0).items.size());
    }
    @Test public void partialRefundOrRefundInDuplicateExcludesEntireOrder() {
        String base = standard("菜名：鸡腿饭 数量：1 单品实付：18.00");
        assertTrue(one(base + "\n部分退款：2.00").itemSummaries.isEmpty());
        OrderAnalysis.Report merged = OrderAnalysis.analyze(Arrays.asList(new OrderAnalysis.Capture("a", base), new OrderAnalysis.Capture("b", base + "\n退款申请中")));
        assertTrue(merged.orders.get(0).refunded); assertTrue(merged.itemSummaries.isEmpty());
    }
    @Test public void cancelledAndUnpaidOrdersRemainButNeverCount() {
        for (String state : Arrays.asList("已取消", "待付款", "交易关闭")) {
            OrderAnalysis.Report result = one(standard("鸡腿饭 ×1 ￥18.00\n状态：" + state));
            assertTrue(result.orders.get(0).cancelled); assertTrue(result.itemSummaries.isEmpty());
        }
    }
    @Test public void unknownOrConflictingSourceRequiresReview() {
        String body = "商家：示例饭馆\n订单号：1234567890\n鸡腿饭 ×1 ￥18.00";
        OrderAnalysis.Report result = one(body);
        assertEquals(OrderAnalysis.UNKNOWN, result.orders.get(0).source); assertTrue(result.itemSummaries.isEmpty());
        OrderAnalysis.Report conflict = OrderAnalysis.analyze(Collections.singletonList(new OrderAnalysis.Capture("a", "来源：美团\n" + body, "淘宝闪购")));
        assertEquals(OrderAnalysis.UNKNOWN, conflict.orders.get(0).source); assertTrue(conflict.orders.get(0).needsReview);
    }
    @Test public void explicitSourceHintCanIdentifyOtherwiseUnbrandedReceipt() {
        OrderAnalysis.Report result = OrderAnalysis.analyze(Collections.singletonList(new OrderAnalysis.Capture("a", "商家：示例饭馆\n订单号：1234567890\n鸡腿饭 ×1 ￥18.00", "me.ele")));
        assertEquals(OrderAnalysis.TAOBAO_ELEME, result.orders.get(0).source); assertEquals(1, result.itemSummaries.size());
    }
    @Test public void missingIdentityDoesNotSilentlyAggregateDuplicates() {
        assertTrue(one("来源：美团\n商家：示例饭馆\n鸡腿饭 ×1 ￥18.00").itemSummaries.isEmpty());
        assertTrue(one("来源：美团\n订单号：1234567890\n鸡腿饭 ×1 ￥18.00").itemSummaries.isEmpty());
    }
    @Test public void multipleOrdersInOneCaptureAreNotMixed() {
        OrderAnalysis.Report result = one(standard("鸡腿饭 ×1 ￥18.00") + "\n订单号：9876543210\n牛肉饭 ×1 ￥30.00");
        assertTrue(result.orders.get(0).needsReview); assertTrue(result.itemSummaries.isEmpty());
    }
    @Test public void weightedAverageAndRangeArePerUnitNotAverageOfAverages() {
        OrderAnalysis.Report result = OrderAnalysis.analyze(Arrays.asList(
                new OrderAnalysis.Capture("a", text("美团", "示例饭馆", "1234567890", "菜名：鸡腿饭 数量：2 单品实付：30.00")),
                new OrderAnalysis.Capture("b", text("美团", "示例饭馆", "1234567891", "菜名：鸡腿饭 数量：1 单品实付：21.00"))));
        OrderAnalysis.ItemSummary s = result.itemSummaries.get(0);
        assertEquals(3, s.quantity); assertEquals(2, s.orderCount); assertEquals(5100, s.totalPaidFen);
        assertEquals(1700, s.averageUnitPriceFen); assertEquals(1500, s.minUnitPriceFen); assertEquals(2100, s.maxUnitPriceFen);
    }
    @Test public void monetaryValuesAreExactAndRoundedOnlyAtDisplayableUnitAverage() {
        OrderAnalysis.ItemSummary s = one(standard("菜名：鸡腿饭 数量：3 单品实付：10.00")).itemSummaries.get(0);
        assertEquals(1000, s.totalPaidFen); assertEquals(333, s.averageUnitPriceFen);
        assertEquals("¥10.00", OrderAnalysis.money(1000L)); assertEquals("未显示", OrderAnalysis.money(null));
    }
    @Test public void zeroPaidItemIsAValidExplicitFreeItem() {
        OrderAnalysis.ItemSummary s = one(standard("菜名：赠送米饭 数量：1 单品实付：0.00")).itemSummaries.get(0);
        assertEquals(0, s.totalPaidFen); assertEquals(0, s.minUnitPriceFen);
    }
    @Test public void invalidQuantitiesOrExcessDecimalPlacesAreNotUsed() {
        assertTrue(one(standard("菜名：鸡腿饭 数量：0 单品实付：18.00")).itemSummaries.isEmpty());
        assertTrue(one(standard("菜名：鸡腿饭 数量：1000 单品实付：18.00")).itemSummaries.isEmpty());
        assertTrue(one(standard("菜名：鸡腿饭 数量：1 单品实付：18.999")).itemSummaries.isEmpty());
        assertTrue(one(standard("菜名：鸡腿饭 数量：1 单品实付：-18.00")).itemSummaries.isEmpty());
    }
    @Test public void negativeCurrencyIsNeverReinterpretedAsPositivePrice() {
        assertTrue(one(standard("鸡腿饭 ×1 -￥18.00")).itemSummaries.isEmpty());
        assertTrue(one(standard("菜名：鸡腿饭 数量：1 单品实付：-￥18.00")).itemSummaries.isEmpty());
        assertTrue(one(standard("菜名：鸡腿饭 数量：1 单品实付：￥-18.00")).itemSummaries.isEmpty());
    }
    @Test public void dateSortAndChineseDateNormalizationWork() {
        OrderAnalysis.Report result = OrderAnalysis.analyze(Arrays.asList(
                new OrderAnalysis.Capture("a", text("美团", "示例饭馆", "1234567890", "鸡腿饭 ×1 ￥18").replace("2026-12-08", "2025年1月2日")),
                new OrderAnalysis.Capture("b", text("美团", "示例饭馆", "1234567891", "鸡腿饭 ×1 ￥18"))));
        assertEquals("2026-12-08", result.orders.get(0).date); assertEquals("2025-01-02", result.orders.get(1).date);
    }
    @Test public void olderOrdersDoNotAffectTheMostRecentThirtyAverages() {
        java.util.List<OrderAnalysis.Capture> captures = new java.util.ArrayList<>();
        captures.add(new OrderAnalysis.Capture("old", text("美团", "示例饭馆", "1234567000", "鸡腿饭 ×1 ￥90").replace("2026-12-08", "2025-01-02")));
        for (int i = 1; i <= 30; i++) {
            captures.add(new OrderAnalysis.Capture("new" + i, text("美团", "示例饭馆", "1234567" + (100 + i), "鸡腿饭 ×1 ￥18")));
        }
        OrderAnalysis.Report result = OrderAnalysis.analyze(captures);
        assertEquals(31, result.inputCount);
        assertEquals(30, result.orders.size());
        assertEquals(1800, result.itemSummaries.get(0).averageUnitPriceFen);
    }
    @Test public void eachPlatformRetainsUpToThirtyRecentOrdersSimultaneously() {
        java.util.List<OrderAnalysis.Capture> captures = new java.util.ArrayList<>();
        for (int i = 1; i <= 31; i++) {
            String date = i == 31 ? "2025-01-01" : "2026-12-08";
            captures.add(new OrderAnalysis.Capture("mt" + i, text("美团", "示例饭馆", "1000000" + (100 + i), "鸡腿饭 ×1 ￥18").replace("2026-12-08", date)));
        }
        for (int i = 1; i <= 30; i++) {
            captures.add(new OrderAnalysis.Capture("tb" + i, text("淘宝闪购", "示例饭馆", "2000000" + (100 + i), "鸡腿饭 ×1 ￥16")));
        }
        OrderAnalysis.Report result = OrderAnalysis.analyze(captures);
        assertEquals(61, result.inputCount);
        assertEquals(60, result.orders.size());
        long mtCount = result.orders.stream().filter(o -> OrderAnalysis.MEITUAN.equals(o.source)).count();
        long tbCount = result.orders.stream().filter(o -> OrderAnalysis.TAOBAO_ELEME.equals(o.source)).count();
        assertEquals(30, mtCount);
        assertEquals(30, tbCount);
    }
    @Test public void nullAndEmptyInputsAreHarmlessAndModelsDoNotExposeRawText() {
        assertEquals(0, OrderAnalysis.analyze(null).inputCount);
        assertTrue(OrderAnalysis.analyze(Collections.emptyList()).orders.isEmpty());
        OrderAnalysis.Report result = one(""); assertEquals(1, result.reviewCount);
        for (java.lang.reflect.Field field : OrderAnalysis.Order.class.getFields()) assertFalse(field.getName().toLowerCase().contains("text"));
        try { result.orders.clear(); fail("Report must be immutable"); } catch (UnsupportedOperationException expected) { }
    }
}
