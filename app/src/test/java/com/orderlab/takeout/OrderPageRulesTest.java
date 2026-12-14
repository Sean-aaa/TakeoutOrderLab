package com.orderlab.takeout;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public class OrderPageRulesTest {
    @Test public void knownMeituanListCanContinueAfterHeaderScrollsOffScreen() {
        assertTrue(OrderPageRules.isMeituanListContinuation(labels("下单时间 2026-12-08 12:00", "已完成")));
        assertFalse(OrderPageRules.isMeituanListContinuation(labels("下单时间 2026-12-08 12:00", "联系商家")));
        assertFalse(OrderPageRules.isMeituanListContinuation(labels("再来一单")));
    }

    @Test public void deliveredTaobaoReceiptCanScrollFromHeaderToPriceDetails() {
        assertTrue(OrderPageRules.isDetail("taobao", labels("订单已送到指定位置", "联系商家", "联系骑士"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("全部订单", "订单已送到指定位置", "联系商家", "联系骑士"), GENERIC_WEB));
        assertTrue(OrderPageRules.isVisualTaobaoReceiptStart(labels("订单己送到指定位置❯", "联系 商家", "联系 骑士")));
        assertFalse(OrderPageRules.isVisualTaobaoReceiptStart(labels("订单未送到指定位置❯", "联系 商家", "联系 骑士")));
    }
    private static final String MT_DETAIL =
            "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity";
    private static final String GENERIC_WEB = "com.taobao.android.tms.TMSActivity";
    private static List<String> labels(String... values) { return Arrays.asList(values); }

    @Test public void onlyKnownConsumerPackagesAreSupported() {
        assertEquals("taobao", OrderPageRules.platform("com.taobao.taobao"));
        assertEquals("taobao", OrderPageRules.platform("me.ele"));
        assertEquals("meituan", OrderPageRules.platform("com.sankuai.meituan"));
        assertEquals("meituan", OrderPageRules.platform("com.sankuai.meituan.takeoutnew"));
        for (String pkg : labels(null, "", "me.ele.napos", "com.taobao.taobao.fake", "com.orderlab.takeout"))
            assertEquals("unknown", OrderPageRules.platform(pkg));
    }

    @Test public void taobaoObservedFlashListIsRecognizedWithoutTreatingItAsDetail() {
        List<String> page = labels("全部订单", "闪购已选中", "示例饭馆", "已送达", "¥", "25.00");
        assertTrue(OrderPageRules.isList("taobao", page, GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", page, GENERIC_WEB));
    }

    @Test public void ordinaryTaobaoOrdersAndIncompletePagesDoNotStartNavigation() {
        assertFalse(OrderPageRules.isList("taobao", labels("全部订单", "已完成", "¥25"), GENERIC_WEB));
        assertFalse(OrderPageRules.isList("taobao", labels("闪购", "已送达", "¥25"), GENERIC_WEB));
        assertFalse(OrderPageRules.isList("taobao", labels("全部订单", "闪购", "¥25"), GENERIC_WEB));
        assertFalse(OrderPageRules.isList("taobao", labels("全部订单", "闪购", "已送达"), GENERIC_WEB));
    }

    @Test public void taobaoDetailNeedsAllReceiptFieldsAndNoListHeading() {
        List<String> page = labels("配送费", "￥2.00", "实付款：￥25.00", "下单时间 2026-12-08 12:30");
        assertTrue(OrderPageRules.isDetail("taobao", page, GENERIC_WEB));
        assertFalse(OrderPageRules.isList("taobao", page, GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("配送费", "实付款"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("配送费", "下单时间"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("实付款", "下单时间"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("全部订单", "配送费", "实付款", "下单时间"), GENERIC_WEB));
    }

    @Test public void marketingTextAndGenericActivityAreNotReceiptEvidence() {
        assertFalse(OrderPageRules.isDetail("taobao", Collections.emptyList(), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("配送费优惠", "实付款说明", "下单时间规则"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("meituan", labels("配送费", "实付款", "下单时间"), GENERIC_WEB));
    }

    @Test public void meituanNativeDetailWorksBeforeSparseLabelsArrive() {
        assertTrue(OrderPageRules.isDetail("meituan", Collections.emptyList(), MT_DETAIL));
        assertTrue(OrderPageRules.isDetail("meituan", null, MT_DETAIL));
        assertFalse(OrderPageRules.isDetail("taobao", null, MT_DETAIL));
        assertFalse(OrderPageRules.isDetail("unknown", null, MT_DETAIL));
        assertFalse(OrderPageRules.isDetail("meituan", null, "WMOrderDetailActivity"));
        assertFalse(OrderPageRules.isDetail("meituan", null, MT_DETAIL + "Other"));
    }

    @Test public void meituanListNeedsHeaderAndTwoDistinctOrderTimes() {
        List<String> page = labels("我的订单, 全部", "下单时间 2026-12-08 12:30:00", "下单时间 2026-12-07 13:00:00");
        assertTrue(OrderPageRules.isList("meituan", page, "android.app.Activity"));
        assertFalse(OrderPageRules.isDetail("meituan", page, "android.app.Activity"));
        assertFalse(OrderPageRules.isList("meituan", page, MT_DETAIL));
        assertFalse(OrderPageRules.isList("meituan", labels("下单时间 2026-12-08", "下单时间 2026-12-07"), null));
        assertFalse(OrderPageRules.isList("meituan", labels("我的订单", "下单时间 2026-12-08"), null));
    }

    @Test public void duplicatedOrReformattedNodesDoNotCreateTwoOrders() {
        assertFalse(OrderPageRules.isList("meituan", labels("我的订单",
                "下单时间 2026-12-08 08:30", "下单时间：2026-12-8 8:30:00"), null));
        assertFalse(OrderPageRules.isList("meituan", labels("我的订单",
                "下单时间 2026-12-08", "下单时间 2026-12-08"), null));
    }

    @Test public void meituanClicksTimestampRatherThanStatusOrRestaurant() {
        assertTrue(OrderPageRules.isListAnchor("meituan", "下单时间 2026-12-08 12:30:59"));
        assertTrue(OrderPageRules.isListAnchor("meituan", " 下单时间：\n2026-12-8 "));
        for (String value : labels("已送达", "已完成", "示例饭馆", "再来一单", "评价", "下单时间",
                "送达时间 2026-12-08", "下单时间 2026-12-08 12:30 去店铺", "下单时间 2026-02-30",
                "下单时间 2026-12-08 24:00", "下单时间 2026-12-08 12:60", "下单时间 2026-12-08 12:30:60"))
            assertFalse(value, OrderPageRules.isListAnchor("meituan", value));
    }

    @Test public void taobaoAnchorsAreExactObservedStatusesOnly() {
        assertTrue(OrderPageRules.isListAnchor("taobao", "已送达"));
        assertTrue(OrderPageRules.isListAnchor("taobao", " 已完成 "));
        for (String value : labels("订单已送达", "已送达 查看店铺", "已取消", "待付款", "确认收货", "再来一单", "评价", "退款"))
            assertFalse(value, OrderPageRules.isListAnchor("taobao", value));
        assertFalse(OrderPageRules.isListAnchor("unknown", "已送达"));
    }

    @Test public void expansionCannotSelectPurchasesSupportOrGenericMore() {
        assertTrue(OrderPageRules.isDetailExpand("展开全部商品"));
        assertTrue(OrderPageRules.isDetailExpand("查看全部商品"));
        assertTrue(OrderPageRules.isDetailExpand("展开订单信息"));
        for (String value : labels("更多", "展开", "查看全部", "更多优惠", "再来一单", "联系商家", "申请退款", "确认收货"))
            assertFalse(value, OrderPageRules.isDetailExpand(value));
    }

    @Test public void exactPriceBreakdownTitlesAndClearReadActionsAreRecognized() {
        for (String title : labels("付费明细", "支付明细", "付款明细", "价格明细", "费用明细", "实付明细", "消费明细", "订单金额明细")) {
            assertTrue(title, OrderPageRules.isPriceDetails(title));
            assertTrue(title, OrderPageRules.isPriceDetails("查看" + title));
            assertTrue(title, OrderPageRules.isPriceDetails("展开" + title));
            assertFalse(title, OrderPageRules.isExpandedPriceDetails(title));
        }
        assertTrue(OrderPageRules.isPriceDetails("点击查看费用明细"));
        assertTrue(OrderPageRules.isPriceDetails("点击展开价格明细"));
        assertTrue(OrderPageRules.isPriceDetails(" 查看 价格明细 "));
    }

    @Test public void collapsedAccessibilityLabelsAndChevronsRemainOpenable() {
        for (String value : labels("价格明细 >", "价格明细＞", "价格明细 ›", "价格明细 ▼",
                "价格明细，按钮，已折叠", "价格明细（未展开）", "价格明细展开按钮",
                "价格明细 collapsed", "价格明细 [可展开]", "价格明细\n已收起", "费用明细，点击展开")) {
            assertTrue(value, OrderPageRules.isPriceDetails(value));
            assertFalse(value, OrderPageRules.isExpandedPriceDetails(value));
        }
    }

    @Test public void expandedBreakdownsMustNotBeClickedClosed() {
        for (String value : labels("收起价格明细", "点击收起费用明细", "价格明细 收起", "价格明细 已展开",
                "价格明细▲", "价格明细 收起按钮", "价格明细（已展开）", "费用明细，expanded，button")) {
            assertTrue(value, OrderPageRules.isExpandedPriceDetails(value));
            assertFalse(value, OrderPageRules.isPriceDetails(value));
        }
    }

    @Test public void conflictingStatesAndUnrelatedPriceActionsFailClosed() {
        for (String value : labels(null, "", "立即付款", "去支付", "查看付费课程", "更多", "查看全部",
                "价格明细领取红包", "价格明细 点击领取红包", "广告 价格明细", "价格明细帮助",
                "查看价格明细并支付", "实付明细退款", "展开价格明细 已展开", "收起价格明细 未展开",
                "价格明细 已展开 已折叠", "支付明细 确认付款", "订单明细")) {
            assertFalse(String.valueOf(value), OrderPageRules.isPriceDetails(value));
            assertFalse(String.valueOf(value), OrderPageRules.isExpandedPriceDetails(value));
        }
    }

    @Test public void screenshotLikeDeliveredTaobaoDetailDoesNotNeedHiddenOrderTime() {
        List<String> page = labels("订单已送到指定位置", "配送费", "¥2.00", "打包费", "¥1.00", "价格明细 ∨");
        assertTrue(OrderPageRules.isDetail("taobao", page, GENERIC_WEB));
        assertFalse(OrderPageRules.isList("taobao", page, GENERIC_WEB));
        assertTrue(OrderPageRules.isDetail("taobao", labels("订单已送到指定位置", "配送费：¥2", "实付款：¥22"), GENERIC_WEB));
        assertTrue(OrderPageRules.isDetail("taobao", labels("订单已送到指定位置", "配送费", "价格明细 已展开"), GENERIC_WEB));
    }

    @Test public void priceHeadingOrShortRowStatusCannotTurnListOrCheckoutIntoDetail() {
        assertFalse(OrderPageRules.isDetail("taobao", labels("价格明细", "配送费", "¥2"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("已送达", "配送费", "价格明细"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("订单已送到指定位置", "价格明细"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("全部订单", "订单已送到指定位置", "配送费", "价格明细"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("闪购已选中", "订单已送到指定位置", "配送费", "价格明细"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("订单已送到指定位置", "配送费", "价格明细", "下单时间 2026-12-08", "下单时间 2026-12-07"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("taobao", labels("订单已送到指定位置", "配送费", "价格明细", "确认支付 ¥22"), GENERIC_WEB));
        assertFalse(OrderPageRules.isDetail("meituan", labels("订单已送到指定位置", "配送费", "价格明细"), GENERIC_WEB));
    }

    @Test public void amountPanelNeedsDistinctFieldKindsCurrencyAndClearContext() {
        assertTrue(OrderPageRules.isVerifiedAmountsPanel(labels("价格明细", "商品金额", "¥20", "配送费", "¥2")));
        assertTrue(OrderPageRules.isVerifiedAmountsPanel(labels("支付明细 已展开", "实付：¥22", "配送费：¥2")));
        assertFalse(OrderPageRules.isVerifiedAmountsPanel(labels("价格明细")));
        assertFalse(OrderPageRules.isVerifiedAmountsPanel(labels("价格明细", "配送费", "配送费", "¥2")));
        assertFalse(OrderPageRules.isVerifiedAmountsPanel(labels("价格明细", "商品金额", "配送费")));
        assertFalse(OrderPageRules.isVerifiedAmountsPanel(labels("价格明细 未展开", "商品金额", "¥20", "配送费", "¥2")));
        assertFalse(OrderPageRules.isVerifiedAmountsPanel(labels("价格明细", "商品金额", "¥20", "配送费", "¥2", "去支付")));
        assertFalse(OrderPageRules.isVerifiedAmountsPanel(labels("全部订单", "价格明细", "商品金额", "¥20", "配送费", "¥2")));
        assertFalse(OrderPageRules.isVerifiedAmountsPanel(null));
    }

    @Test public void openedReceiptMayHideTitleAndSplitMoneyIntoSeparateNodes() {
        assertTrue(OrderPageRules.hasReceiptChargeFields(labels("打包费", "配送费", "¥", "2.00", "3.00")));
        assertTrue(OrderPageRules.hasReceiptChargeFields(labels("商品金额", "实付款", "￥22.90")));
        assertTrue(OrderPageRules.hasReceiptChargeFields(labels("打包费", "配送费：3.00元")));
        assertFalse(OrderPageRules.hasReceiptChargeFields(labels("打包费", "配送费", "¥")));
        assertFalse(OrderPageRules.hasReceiptChargeFields(labels("配送费", "配送费用", "¥", "3.00")));
        assertFalse(OrderPageRules.hasReceiptChargeFields(labels("全部订单", "打包费", "配送费", "¥2")));
        assertFalse(OrderPageRules.hasReceiptChargeFields(labels("打包费", "配送费", "¥2", "去支付")));
        assertFalse(OrderPageRules.hasReceiptChargeFields(null));
    }

    @Test public void tabsAreExactAndPlatformScoped() {
        assertTrue(OrderPageRules.isOrderTab("taobao", "订单"));
        assertTrue(OrderPageRules.isOrderTab("meituan", "我的订单"));
        assertFalse(OrderPageRules.isOrderTab("unknown", "订单"));
        assertTrue(OrderPageRules.isOrderTab("taobao", "全部订单"));
        assertTrue(OrderPageRules.isOrderTab("taobao", "闪购未选中"));
        assertFalse(OrderPageRules.isOrderTab("meituan", "删除我的订单"));
    }

    @Test public void visualPriceHeadingAllowsOnlyKnownMonetarySuffixes() {
        for (String value : labels("价格明细", "价格明细 实付 ¥24.6 >", "查看价格明细 已优惠￥5 实付￥24.60",
                "价格明细 配送费2元 打包费¥1.00 ∨", "价格明细 ￥24.60", "费用明细 合计24.60 展开"))
            assertTrue(value, OrderPageRules.isVisualPriceDetails(value));
        for (String value : labels(null, "", "广告 价格明细", "价格明细 优惠活动", "价格明细 领取红包5元",
                "价格明细 实付¥24.60 立即支付", "价格明细 实付¥24.60 去 支 付", "价格明细 查看店铺",
                "价格明细24.60", "价格明细 配送费优惠", "价格明细 ¥24.600", "价格明细 实付￥24.6 收起",
                "收起价格明细 实付￥24.6", "价格明细 已展开 实付￥24.6", "价格明细 ¥24.6 已展开 已折叠"))
            assertFalse(String.valueOf(value), OrderPageRules.isVisualPriceDetails(value));
    }

    @Test public void visualReceiptRecognizesCompletedAndBelowFoldReceiptShapes() {
        assertTrue(OrderPageRules.isVisualTaobaoReceipt(labels("订单已送到指定位置", "配送费", "价格明细 实付 ¥24.6 >")));
        assertTrue(OrderPageRules.isVisualTaobaoReceipt(labels("订单已完成", "配送费：¥2", "实付：¥24.6")));
        assertTrue(OrderPageRules.isVisualTaobaoReceipt(labels("配送费", "实付款", "下单时间")));
        assertTrue(OrderPageRules.isVisualTaobaoReceipt(labels("价格明细 实付 ¥24.6", "配送费 ¥2 打包费 ¥1")));
        assertTrue(OrderPageRules.isVisualTaobaoReceipt(labels("价格明细 配送费2元 打包费1元 实付24.6元")));
        assertTrue(OrderPageRules.isVisualTaobaoReceipt(labels("价格明细 收起", "配送费", "打包费", "￥", "2.00")));
        assertFalse(OrderPageRules.isVisualTaobaoReceipt(labels("价格明细", "配送费")));
        assertFalse(OrderPageRules.isVisualTaobaoReceipt(labels("价格明细", "示例菜品 ¥20")));
        assertFalse(OrderPageRules.isVisualTaobaoReceipt(labels("已送达", "价格明细")));
        assertFalse(OrderPageRules.isVisualTaobaoReceipt(labels("价格明细帮助", "配送费 ¥2")));
        assertFalse(OrderPageRules.isVisualTaobaoReceipt(null));
    }

    @Test public void visualReceiptRejectsCheckoutListShopAndUnfinishedOrdersBeforePositiveSignals() {
        for (String forbidden : labels("全部订单 待评价", "我的订单", "店铺首页", "购物车", "选规格", "确认订单",
                "立即支付 ¥24.6", "合计¥24.6 确认下单", "去 支 付", "骑士配送中", "商家已接单", "订单已取消")) {
            assertFalse(forbidden, OrderPageRules.isVisualTaobaoReceipt(labels("订单已送到指定位置",
                    "价格明细 实付¥24.6", "配送费¥2", forbidden)));
        }
        assertFalse(OrderPageRules.isVisualTaobaoReceipt(labels("价格明细", "配送费¥2", "商品", "评价", "商家")));
        assertFalse(OrderPageRules.isVisualTaobaoReceipt(labels("价格明细 实付¥24.6 立即支付", "配送费¥2")));
    }

    @Test public void visualReceiptStartRequiresOrderEvidenceBeyondTheFeeFooter() {
        assertFalse(OrderPageRules.isVisualTaobaoReceiptStart(labels("价格明细 实付 ¥24.6", "配送费 ¥2 打包费 ¥1")));
        assertTrue(OrderPageRules.isVisualTaobaoReceiptStart(labels("订单已送到指定位置 >", "配送费 ¥2", "价格明细 实付 ¥24.6")));
        assertTrue(OrderPageRules.isVisualTaobaoReceiptStart(labels("订单已送到指定位置 〉", "联系商家", "申请售后")));
    }

    @Test public void visualPriceDetailsKeepsExpandedStateEvenWithOrderTotalAndDiscount() {
        assertTrue(OrderPageRules.isVisualPriceDetailsExpanded("价格明细 ^ 总优惠¥19.1 实付¥24.6"));
        assertFalse(OrderPageRules.isVisualPriceDetails("价格明细 ^ 总优惠¥19.1 实付¥24.6"));
        assertTrue(OrderPageRules.isVisualPriceDetails("价格明细 ﹀ 总优惠¥19.1 实付¥24.6"));
        assertTrue(OrderPageRules.isVisualPriceDetails("价格 明细 ﹀ 总优惠¥19.1 实付¥24.6"));
        assertTrue(OrderPageRules.isTaobaoSummaryHeading("价格明细 V 总优惠¥19.1 实付Y24.6"));
        assertTrue(OrderPageRules.hasTaobaoSummaryPaid("实 付 Y24.6"));
        assertEquals("24.6", OrderPageRules.taobaoSummaryPaid("总优惠¥19.1 实付¥24.6"));
        assertEquals("", OrderPageRules.taobaoSummaryPaid("实付¥22.8 实付¥24.6"));
        assertFalse(OrderPageRules.isTaobaoSummaryHeading("价格明细表"));
        assertFalse(OrderPageRules.isTaobaoSummaryHeading("价格明细 V 实付¥24.6 立即购买"));
        assertEquals(Set.of("商品小计", "平台红包"), OrderPageRules.visualBreakdownEntries(labels("商品小计 ¥30", "平台红包 ¥5", "整单付款 ¥24.6")));
    }

    @Test public void missingOrUnknownInputStopsSafely() {
        for (String platform : labels(null, "", "unknown", "TAOBAO")) {
            assertFalse(OrderPageRules.isList(platform, labels("全部订单", "闪购", "已送达", "¥1"), null));
            assertFalse(OrderPageRules.isDetail(platform, labels("配送费", "实付款", "下单时间"), null));
        }
        assertFalse(OrderPageRules.isList("taobao", null, null));
        assertFalse(OrderPageRules.isDetail("taobao", null, null));
        assertFalse(OrderPageRules.isListAnchor("taobao", null));
        assertFalse(OrderPageRules.isDetailExpand(null));
        assertFalse(OrderPageRules.isOrderTab("meituan", null));
    }

    @Test public void paymentActionsAreStrictlyForbiddenAndOnlyFreeCouponClaimsAreAllowed() {
        for (String danger : labels("提交订单", "立即支付 ¥18.5", "去支付", "确认付款", "免密支付",
                "立即开通会员", "9.9元购买神券包", "确认下单")) {
            assertTrue(danger, OrderPageRules.isForbiddenPaymentAction(danger));
            assertFalse(danger, OrderPageRules.isSafeCouponClaimAction(danger));
        }
        for (String safe : labels("立即领取", "一键领取", "免费领取", "开心收下", "领取红包", "领券", "免费膨胀")) {
            assertFalse(safe, OrderPageRules.isForbiddenPaymentAction(safe));
            assertTrue(safe, OrderPageRules.isSafeCouponClaimAction(safe));
        }
        assertFalse(OrderPageRules.isSafeCouponClaimAction("1元领红包"));
        assertFalse(OrderPageRules.isSafeCouponClaimAction("开通省钱卡领券"));
    }

    @Test public void checkoutPreviewAndStoreScreensAreRecognizedForReadOnlyQuoteCapture() {
        assertTrue(OrderPageRules.isCheckoutPreviewScreen(labels("确认订单", "配送费 ¥1.00", "打包费 ¥1.00", "合计 ¥17.60", "提交订单")));
        assertTrue(OrderPageRules.isCheckoutPreviewScreen(labels("西贡码头(彩虹苑店)", "打包费", "¥1", "¥24.9", "共减¥21.8", "立即支付")));
        assertFalse(OrderPageRules.isCheckoutPreviewScreen(labels("全部订单", "确认订单", "配送费 ¥1.00", "提交订单")));
        assertTrue(OrderPageRules.isStoreOrDishScreen(labels("商品", "评价", "商家", "两荤两素随心选+米饭", "¥22.80", "去结算")));
        assertTrue(OrderPageRules.isStoreOrDishScreen(labels("点餐", "评价 2798", "商家", "碳烤大油边", "¥23.8")));
        // Multi-store promo feed pages should not be classified as an open store.
        assertFalse(OrderPageRules.isStoreOrDishScreen(labels("社群福利", "限量叠加红包", "综合排序", "红包最大",
                "风情大排档(长隆店)", "起送¥45", "免配送费")));
        assertTrue(OrderPageRules.isSearchEntry("搜索栏"));
        assertFalse(OrderPageRules.isSearchEntry("搜索订单"));
        assertTrue(OrderPageRules.isTaobaoFlashTabUnselected("闪购,未选中"));
        assertTrue(OrderPageRules.isTaobaoFlashTabUnselected("闪购,按钮"));
        assertTrue(OrderPageRules.isTaobaoFlashTabSelected("已选中,闪购,按钮"));
    }
}
