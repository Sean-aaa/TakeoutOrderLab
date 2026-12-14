package com.orderlab.takeout;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class LiveOrderTextTest {
    private static String detail(String... rows) { return LiveOrderText.fromDetail("美团", Arrays.asList(rows), ""); }
    private static OrderAnalysis.Report analyze(String text) {
        return OrderAnalysis.analyze(Collections.singletonList(new OrderAnalysis.Capture("native", text)));
    }
    @Test public void labelledOrderIdCanBeInlineOrSplitAndCopyIsNotPartOfId() {
        assertEquals("123456789012345678", LiveOrderText.orderId(Arrays.asList("订单编号", "123456789012345678", "复制")));
        assertEquals("123456789012345678", LiveOrderText.orderId(Collections.singletonList("订单号：123456789012345678 复制")));
        assertEquals("MT202612080001", LiveOrderText.orderId(Collections.singletonList("订单号 MT202612080001")));
    }
    @Test public void phonesTrackingNumbersAndUnlabelledDigitsAreNotOrderIds() {
        assertEquals("", LiveOrderText.orderId(Arrays.asList("13800138000", "运单号", "123456789012345678")));
        assertEquals("", LiveOrderText.orderId(Arrays.asList("订单号", "13800138000")));
        assertEquals("", LiveOrderText.orderId(Arrays.asList("订单号", "010-12345678")));
        assertEquals("", LiveOrderText.orderId(Arrays.asList("订单号", "1234")));
    }
    @Test public void identicalRepeatedIdsAreStrongButConflictingIdsAreNot() {
        assertEquals("123456789012345678", LiveOrderText.orderId(Arrays.asList("订单号：123456789012345678", "订单编号：123456789012345678")));
        assertEquals("", LiveOrderText.orderId(Arrays.asList("订单号：123456789012345678", "订单编号：223456789012345678")));
    }
    @Test public void splitFinancialLabelsStayOrderLevelAndFeesStaySeparate() {
        String result = detail("实付款", "¥", "22.90", "配送费", "3.00", "下单时间", "2026-12-08 12:30");
        assertTrue(result.contains("订单实付：22.90")); assertTrue(result.contains("配送费：3.00"));
        assertTrue(result.contains("日期：2026-12-08")); assertFalse(result.contains("菜名"));
    }
    @Test public void failedOrAmbiguousMoneyFieldNeverConsumesAnotherFieldAsMoney() {
        String result = detail("实付", "配送费", "3.00", "实付：20.00", "实付款：21.00");
        assertFalse(result.contains("订单实付"));
        assertTrue(result.contains("配送费：3.00"));
        assertFalse(detail("实付：-20.00", "配送费：￥-3.00").contains("订单实付"));
    }

    @Test public void verifiedLiveReceiptPreservesPackageChoicesAndSeparateCharges() {
        java.util.List<String> visible = Arrays.asList("商家名称：示例饭馆", "订单编号：123456789012345678", "实付 ¥22.8", "实付 ¥0.8", "配送费：¥3.90", "实付 ¥24.6");
        java.util.List<String> verified = Arrays.asList("菜名：【套餐】两荤两素+米饭 数量：1 单品实付：22.80",
                "套餐选项（【套餐】两荤两素+米饭）：西红柿炒鸡蛋/锅包肉/土豆炖鸡腿/炝炒小油菜",
                "配送费：0.80", "打包费：1.00", "订单实付：24.60");
        String result = LiveOrderText.fromLiveDetail("taobao", visible, "", verified);
        OrderAnalysis.Order order = OrderAnalysis.analyze(Collections.singletonList(
                new OrderAnalysis.Capture("一笔", result, "淘宝闪购"))).orders.get(0);
        assertEquals(1, order.items.size());
        assertEquals(Long.valueOf(2280), order.items.get(0).paidFen);
        assertEquals("西红柿炒鸡蛋/锅包肉/土豆炖鸡腿/炝炒小油菜", order.items.get(0).options);
        assertEquals(Long.valueOf(2460), order.orderPaidFen);
        assertEquals(Long.valueOf(80), order.deliveryFeeFen);
        assertEquals(Long.valueOf(100), order.packingFeeFen);
    }

    @Test public void unscopedLivePaymentCannotBecomeOrderTotal() {
        String result = LiveOrderText.fromLiveDetail("meituan", Arrays.asList("实付", "22.80", "¥24.60"), "", Collections.emptyList());
        assertFalse(result.contains("订单实付"));
    }

    @Test public void displayedDetailPriceIsKeptWithoutCountingItAsPaid() {
        String result = LiveOrderText.fromLiveDetail("meituan", Arrays.asList("商家名称：示例饭馆", "订单编号：123456789012345678"),
                "", Collections.singletonList("菜名：宫保鸡丁 数量：1 明细价：¥22.80"));
        OrderAnalysis.Report report = OrderAnalysis.analyze(Collections.singletonList(new OrderAnalysis.Capture("一笔", result, "美团")));
        OrderAnalysis.Item dish = report.orders.get(0).items.get(0);
        assertEquals(Long.valueOf(2280), dish.detailPriceFen);
        assertNull(dish.paidFen);
        assertTrue(report.itemSummaries.isEmpty());
    }
    @Test public void safeMetadataEchoDoesNotPretendToHaveMerchantOrDishes() {
        String result = LiveOrderText.fromDetail("taobao", Arrays.asList("美团外卖", "联系商家", "再来一单", "全部订单", "已送达"), "下单时间 2026-12-08 12:30");
        assertTrue(result.contains("来源：淘宝闪购")); assertTrue(result.contains("日期：2026-12-08"));
        assertFalse(result.contains("商家：")); assertFalse(result.contains("菜名：")); assertFalse(result.contains("订单号："));
    }
    @Test public void onlyExplicitMerchantOrCollectorMarkedTitleIsUsed() {
        assertTrue(detail("商家名称", "老乡鸡(科大店)").contains("商家：老乡鸡(科大店)"));
        assertTrue(detail("店铺标题：麦当劳(大学店)").contains("商家：麦当劳(大学店)"));
        assertFalse(detail("老乡鸡(科大店)", "联系商家", "再来一单").contains("商家："));
    }
    @Test public void addressAndPhoneAreNeverReturnedEvenWhenMistakenlyAfterBusinessLabel() {
        String result = detail("收货地址", "广东省深圳市南山区学府路1号楼302室", "联系电话", "13800138000", "商家", "张先生 13800138000", "菜名", "广东省深圳市南山区学府路1号楼302室", "数量", "1");
        assertFalse(result.contains("13800138000")); assertFalse(result.contains("302室")); assertFalse(result.contains("张先生")); assertFalse(result.contains("菜名："));
    }
    @Test public void fullExplicitSplitItemProducesTrustworthyRowAndIntegratesWithParser() {
        String result = detail("订单编号", "123456789012345678", "商家名称", "示例饭馆", "菜名", "宫保鸡丁", "数量", "2", "单品实付", "36.00", "实付款", "40.00", "配送费", "4.00");
        assertTrue(result.contains("菜名：宫保鸡丁 数量：2 单品实付：36.00"));
        OrderAnalysis.ItemSummary summary = analyze(result).itemSummaries.get(0);
        assertEquals(2, summary.quantity); assertEquals(3600, summary.totalPaidFen); assertEquals(1800, summary.averageUnitPriceFen);
    }
    @Test public void missingSingleItemPaidDoesNotReuseWholeOrderTotal() {
        String result = detail("菜名：鸡腿饭", "数量", "1", "实付", "18.00");
        assertTrue(result.contains("菜名：鸡腿饭 数量：1 明细价格未显示"));
        assertTrue(result.contains("订单实付：18.00")); assertFalse(result.contains("单品实付"));
    }
    @Test public void unlabelledRowMoneyRemainsUnpricedBecauseItMayBeOriginalPrice() {
        String result = detail("鸡腿饭 ×1 ￥18.00", "实付：15.00");
        assertTrue(result.contains("菜名：鸡腿饭 数量：1 明细价格未显示")); assertFalse(result.contains("单品实付"));
    }
    @Test public void plainDishTitleRequiresImmediatelyAdjacentQuantity() {
        assertTrue(detail("招牌牛肉面", "×1").contains("菜名：招牌牛肉面 数量：1 明细价格未显示"));
        assertFalse(detail("招牌牛肉面", "配送费", "3.00", "×1").contains("菜名："));
        assertFalse(detail("配送费", "×1").contains("菜名："));
    }
    @Test public void unknownInterleavedTextBreaksSingleItemPriceBinding() {
        String result = detail("菜名：鸡腿饭", "数量：1", "订单信息", "单品实付", "18.00");
        assertTrue(result.contains("明细价格未显示")); assertFalse(result.contains("单品实付"));
    }
    @Test public void shiftedItemBlocksCannotBorrowAnotherDishPrice() {
        String result = detail("菜名：鸡腿饭", "数量：1", "菜名：牛肉饭", "数量：1", "单品实付：22.00");
        assertTrue(result.contains("菜名：鸡腿饭 数量：1 明细价格未显示"));
        assertTrue(result.contains("菜名：牛肉饭 数量：1 单品实付：22.00"));
    }
    @Test public void duplicateScrollRowsLosePriceRatherThanCountingItTwice() {
        String result = detail("菜名：鸡腿饭 数量：1 单品实付：18.00", "菜名：鸡腿饭 数量：1 单品实付：18.00");
        assertFalse(result.contains("单品实付：")); assertTrue(result.contains("明细价格未显示"));
    }
    @Test public void refundStatusIsRetainedButRefundEntryButtonIsNotARefund() {
        assertTrue(detail("已完成", "部分退款").contains("状态：退款相关"));
        assertTrue(detail("退款金额", "2.00").contains("状态：退款相关"));
        assertFalse(detail("已送达", "申请退款", "退款须知").contains("退款相关"));
        assertTrue(detail("已完成", "待支付").contains("状态：待付款"));
    }
    @Test public void unknownAndConflictingMerchantIsNotGuessed() {
        String result = detail("商家：A饭馆", "商家：B饭馆", "订单号：123456789012345678", "菜名：鸡腿饭 数量：1 单品实付：18");
        assertFalse(result.contains("商家：")); assertTrue(analyze(result).itemSummaries.isEmpty());
        assertEquals("来源：未知来源", LiveOrderText.fromDetail("unknown", Collections.emptyList(), ""));
    }
    @Test public void datesMustBeFullValidDatesAndDoNotLeakListRowText() {
        String result = LiveOrderText.fromDetail("me.ele", Collections.emptyList(), "订单 2026年12月8日 张先生 13800138000");
        assertEquals("来源：饿了么\n日期：2026-12-08", result);
        assertFalse(detail("下单时间", "2026-02-30").contains("日期："));
        assertFalse(LiveOrderText.fromDetail("美团", Collections.emptyList(), "昨天 12:30").contains("日期："));
    }
    @Test public void nullAndEmbeddedNewlinesAreSupportedWithoutRetainingInput() {
        assertEquals("来源：未知来源", LiveOrderText.fromDetail(null, null, null));
        String result = detail("订单编号\n123456789012345678", null, "实付\n¥20.00");
        assertTrue(result.contains("订单号：123456789012345678")); assertTrue(result.contains("订单实付：20.00"));
    }
    @Test public void nearIdenticalOcrScrollVariantsOfSameDishCollapseToOneDish() {
        List<String> variants = Arrays.asList(
                "菜名：雪域·牦牛乳恰安莫 数量：1 明细价：31.00",
                "菜名：雪域牦牛乳恰安莫 数量：1 明细价：31.00",
                "菜名：雪域-牦牛乳恰安莫 数量：1 明细价：31.00");
        String result = LiveOrderText.fromLiveDetail("taobao", Arrays.asList("订单编号：8041120408363791680", "商家名称：喜茶"), "", variants);
        OrderAnalysis.Report rep = analyze(result);
        assertEquals(1, rep.orders.get(0).items.size());
    }
    @Test public void sanitizeTextMasksPhonesAndAddresses() {
        String raw = "示例饭馆 联系电话 13800138000 收货地址：测试区1号楼302室";
        String clean = LiveOrderText.sanitizeText(raw);
        assertFalse(clean.contains("13800138000"));
        assertFalse(clean.contains("302室"));
        assertTrue(clean.contains("示例饭馆"));
    }
}
