package com.orderlab.takeout;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class NavigationRegressionTest {
    private static final int W = 942, H = 2048;
    private static final String BBQ = "老地方烧烤(横琴店)";
    private static ReceiptRows.Label row(String text, int left, int top, int right) {
        return new ReceiptRows.Label(text, left, top, right, top + 38);
    }

    @Test public void firstMatchingDeliveryWinsRegardlessOfOcrOrder() {
        ReceiptRows.Label a = row("老地方烧烤(横琴长隆店)", 165, 425, 565);
        ReceiptRows.Label b = row("老地方烧烤(横琴国际休闲旅游岛店)", 165, 1554, 735);
        List<ReceiptRows.Label> rows = List.of(b, row("到店", 856, 1555, 914),
                row("老地方烧烤", 114, 141, 280), row("喜欢老地方烧烤的人也喜欢", 168, 970, 602),
                row(BBQ, 160, 1100, 501), row("外卖", 857, 1100, 918), a, row("外卖", 857, 426, 918));
        assertSame(a, StoreNavigation.deliveryCard(rows, W, H, BBQ, true));
        assertTrue(StoreNavigation.confirmsStore(List.of(a.text, "点菜", "评价"), a.text, true));
        assertFalse(StoreNavigation.matches(BBQ, a.text));
    }

    @Test public void numberedRestaurantAndDineInAlternatives() {
        ReceiptRows.Label a = row("萨莉亚(285 珠海十字门华发商都 2 期店)", 166, 426, 800);
        List<ReceiptRows.Label> rows = List.of(a, row("月售4000+ 起送￥20 配送￥4.2", 210, 480, 653),
                row("萨莉亚意式餐厅(珠海站店)", 166, 925, 705), row("到店", 850, 925, 918));
        assertSame(a, StoreNavigation.deliveryCard(rows, W, H, "萨莉亚", true));
        assertSame(a, StoreNavigation.deliveryCard(rows, W, H, "萨莉亚意式餐厅（华发商都店）", true));
    }

    @Test public void neverOpenDineInCardOrOtherBrand() {
        List<ReceiptRows.Label> rows = List.of(row(BBQ, 165, 430, 600), row("到店", 855, 427, 916),
                row("老地方烧烤食堂", 165, 970, 524), row("外卖", 855, 970, 915));
        assertNull(StoreNavigation.deliveryCard(rows, W, H, BBQ, true));
        assertNull(StoreNavigation.deliveryCard(List.of(row(BBQ + "团购", 165, 422, 818)), W, H, BBQ, true));
    }

    @Test public void wrongMenuIsNotAuthorizedByCardTap() {
        List<String> wrong = List.of("别家餐馆(中心店)", "点餐", "评价", "去结算");
        assertTrue(StoreNavigation.conflictingTitle(wrong, BBQ));
        assertFalse(StoreNavigation.confirmsStore(wrong, BBQ, true));
        assertTrue(StoreNavigation.conflictingTitle(List.of("老地方烧烤(其他店)"), BBQ));
        assertFalse(StoreNavigation.conflictingTitle(List.of("萨莉亚（285 珠海 2 期店）"), "萨莉亚(285珠海2期店)"));
    }

    @Test public void conflictingRestaurantAboveTabsExitsButDishNamesDoNot() {
        assertTrue(StoreNavigation.wrongHeader(List.of(row("别家餐厅", 60, 296, 407)), H, BBQ));
        assertFalse(StoreNavigation.wrongHeader(List.of(row("老地方烧烤", 60, 296, 407)), H, BBQ));
        assertFalse(StoreNavigation.wrongHeader(List.of(row("点餐", 50, 450, 126),
                row("招牌炸鸡", 220, 530, 620)), H, BBQ));
    }

    @Test public void unselectedCategoryCanRetryButNeverUseAnOrderBadge() {
        List<String> page = List.of("搜索订单", "购物", "闪购,未选中", "飞猪", "全部订单", "待收货");
        ReceiptRows.Label tab = row("闪购,未选中,按钮", 315, 256, 395);
        assertSame(tab, TaobaoOrderNavigation.next(List.of(tab, row("闪购", 44, 449, 100)), page, W, H, true));
        assertNull(TaobaoOrderNavigation.next(List.of(row("闪购,已选中", 310, 250, 383)), page, W, H, true));
    }

    @Test public void existingCartCanPreviewWithoutAnotherAdd() {
        List<String> menu = List.of(BBQ, "点餐", "评价2809", "商家", "本店热销TOP", "¥33", "券后约¥19", "去结算");
        assertTrue(StoreNavigation.confirmsStore(menu, BBQ, false));
        assertTrue(StoreNavigation.checkoutAllowed(menu, true, false, true, 0, 0));
        assertFalse(StoreNavigation.checkoutAllowed(menu, false, false, true, 0, 0));
        assertFalse(StoreNavigation.checkoutAllowed(menu, true, false, false, 0, 0));
        assertFalse(StoreNavigation.checkoutAllowed(menu, true, true, true, 1, 1200));
        assertTrue(StoreNavigation.checkoutAllowed(menu, true, true, true, 1, 3100));
        assertFalse(StoreNavigation.checkoutAllowed(menu, true, true, true, 2, 4900));
    }

    @Test public void noPaymentOrReceiptConfirmation() {
        assertTrue(OrderPageRules.isSafeCheckoutBarTrigger("去 结 算"));
        assertTrue(OrderPageRules.isSafeCheckoutBarTrigger("去结算，按钮"));
        assertTrue(OrderPageRules.isSafeCheckoutBarTrigger("去结算（2件）"));
        for (String label : List.of("去结算（支付）", "提交订单", "确认收货", "去付款", "确认下单", "立即支付")) {
            assertFalse(OrderPageRules.isSafeCheckoutBarTrigger(label));
        }
        assertFalse(StoreNavigation.checkoutAllowed(List.of("去结算", "确认订单"), true, true, true, 0, 0));
    }

    @Test public void otherDishCannotBeReportedAsTarget() {
        assertTrue(StoreNavigation.dishPresent(List.of("香辣钉螺 ×1", "¥24"), "香辣钉螺"));
        assertFalse(StoreNavigation.dishPresent(List.of("烤土豆片", "配送费", "¥24"), "香辣钉螺"));
        assertFalse(StoreNavigation.dishPresent(List.of("¥24"), ""));
    }

    @Test public void profileGoesToReceivingInsteadOfAllOrConfirm() {
        ReceiptRows.Label receive = row("待收货", 420, 1042, 520);
        List<String> page = List.of("我的淘宝", "我的订单", "待发货", "待收货", "待评价");
        assertSame(receive, TaobaoOrderNavigation.next(List.of(row("全部", 811, 890, 890),
                row("确认收货", 730, 1540, 880), receive), page, W, H, false));
        assertNull(TaobaoOrderNavigation.next(List.of(row("确认收货", 730, 1540, 880)), page, W, H, false));
    }

    @Test public void flashCategoryWinsOverOrderBadge() {
        ReceiptRows.Label tab = row("闪购", 310, 254, 390);
        ReceiptRows.Label badge = row("闪购", 40, 445, 119);
        List<String> page = List.of("搜索订单", "购物", "闪购", "飞猪", "全部订单", "待收货", "确认收货");
        List<ReceiptRows.Label> rows = List.of(badge, tab, row("全部订单", 67, 357, 187));
        assertSame(tab, TaobaoOrderNavigation.next(rows, page, W, H, false));
        assertNull(TaobaoOrderNavigation.next(List.of(badge), page, W, H, false));
        assertNull(TaobaoOrderNavigation.next(rows, page, W, H, true));
        assertFalse(OrderPageRules.isList("taobao", page, ""));
    }

    @Test public void selectedFlashListRequiresCompletedOrders() {
        assertTrue(OrderPageRules.isList("taobao", List.of("全部订单", "已选中,闪购,按钮", "已送达", "¥24"), ""));
        assertFalse(OrderPageRules.isList("taobao", List.of("全部订单", "闪购未选中", "已完成", "¥24"), ""));
        assertFalse(OrderPageRules.isList("taobao", List.of("全部订单", "闪购已选中", "骑士正在送货", "¥24"), ""));
    }

    private static LivePriceQuoteParser.PlatformQuote quote(String... data) {
        List<String> lines = new java.util.ArrayList<>(List.of("确认订单", "示例餐厅", "炒饭", "打包费", "¥1", "优惠后 ¥23"));
        lines.addAll(List.of(data));
        return LivePriceQuoteParser.parseScreen(OrderAnalysis.TAOBAO_ELEME, "示例餐厅", "炒饭",
                lines, List.of(), List.of(), "", 1L);
    }

    @Test public void discountIsNotTotalWhenAmountsAreSeparateNodes() {
        assertEquals(Long.valueOf(2400), quote("合计","已优惠","¥13","¥24","立即支付","¥24").finalTotalFen);
        assertEquals(Long.valueOf(2400), quote("合计","已优惠","¥","13","¥","24","立即支付").finalTotalFen);
        assertEquals(Long.valueOf(2400), quote("合计 已优惠","¥13","¥24","立即支付").finalTotalFen);
    }

    @Test public void splitPayAmountIncludesPacking() {
        assertEquals(Long.valueOf(2400), quote("立即支付","¥24").finalTotalFen);
        assertEquals(Long.valueOf(2400), quote("提交订单","¥","24").finalTotalFen);
    }

    @Test public void neverSubstituteItemOrDiscountForMissingTotal() {
        assertNull(quote("合计","已优惠","¥13","立即支付"));
        assertNull(quote("立即支付"));
    }

    @Test public void sameWindowCanSupplyTitleAndDishSeparately() {
        ReceiptRows.CheckoutSnapshot snap = ReceiptRows.checkoutFromSources(
                List.of(row("闪购 示例餐厅(中心店)", 80, 805, 414)), W,
                List.of(row("炒饭", 180, 882, 330), row("¥32", 764, 890, 850)), W);
        assertNotNull(snap);
        assertEquals("示例餐厅(中心店)", snap.merchant);
        assertEquals("炒饭", snap.dishName);
    }

    @Test public void conflictingCheckoutSourcesAreRejected() {
        assertNull(ReceiptRows.checkoutFromSources(List.of(row("示例餐厅(东店)", 80, 802, 422)), W,
                List.of(row("示例餐厅(西店)", 80, 802, 422)), W));
    }

    @Test public void couponReturnCanOpenResultsWithoutSubmitEvent() {
        List<String> lines = List.of("老地方烧烤", "地图", "问小团", "全部", "外卖", "团购",
                "综合排序", "神券", "月售4000+ 起送¥19 免配送费", "大家还在搜");
        assertTrue(StoreNavigation.meituanResults(lines));
        assertFalse(StoreNavigation.meituanResults(List.of("领券中心","综合排序","起送¥19")));
        assertFalse(StoreNavigation.meituanResults(List.of("地图","综合排序","立即支付")));
        assertFalse(StoreNavigation.meituanResults(List.of("搜索发现","老地方烧烤","约4个结果")));
    }

    @Test public void firstDeliveryAboveCouponsAndSimilarResults() {
        List<ReceiptRows.Label> rows = List.of(row("老地方烧烤",114,145,280),
                row("老地方烧烤（横琴长隆店）",165,425,543), row("外卖，按钮",857,425,917),
                row("喜欢老地方烧烤的人也喜欢",160,968,565), row("老地方烧烤(横琴国际休闲旅游岛店)",165,1554,720),
                row("到店",857,1554,920), row("使用",35,860,122));
        ReceiptRows.Label chosen = StoreNavigation.meituanTitle(rows, W, H, BBQ);
        assertNotNull(chosen);
        assertEquals(425,chosen.top);
        assertEquals("老地方烧烤(横琴长隆店)",StoreNavigation.cardName(chosen.text));
    }

    @Test public void groupedCardUsesTitleNotCouponOrFood() {
        ReceiptRows.Label group = new ReceiptRows.Label("老地方烧烤（横琴长隆店），外卖，4.7 月售4000+ 起送¥19 免配送费，神券 使用", 21,405,923,929);
        ReceiptRows.Label chosen = StoreNavigation.meituanTitle(List.of(group),W,H,BBQ);
        assertNotNull(chosen);
        assertTrue(chosen.bottom < 500 && chosen.left > 140 && chosen.right < 845);
        assertEquals("老地方烧烤(横琴长隆店)",StoreNavigation.cardName(chosen.text));
    }

    @Test public void splitBranchAndFeesStillOpenFirstTitle() {
        ReceiptRows.Label chosen = StoreNavigation.meituanTitle(List.of(row("老地方烧烤",165,425,341),
                row("（横琴长隆店）",345,426,543),row("月售4000+ 起送¥19",245,480,518)), W,H,BBQ);
        assertNotNull(chosen);
        assertEquals("老地方烧烤(横琴长隆店)", StoreNavigation.cardName(chosen.text));
    }

    @Test public void groupedDineInOrAdDoesNotBecomeDelivery() {
        assertNull(StoreNavigation.meituanTitle(List.of(
                row("老地方烧烤(横琴店)，到店，月售4000+ 起送¥19",165,425,880),
                row("喜欢老地方烧烤的人也喜欢",165,975,850),
                row("老地方烧烤食堂(横琴店)",165,1554,580),
                row("外卖",855,1554,918)), W,H,BBQ));
    }

    @Test public void taobaoFlashResultsWithStoreCardsAreNotSuggestionsAndMatchSameBrandBranch() {
        List<String> taobaoResults = List.of(
                "老地方烧烤", "闪购 超值外卖送到家", "综合", "销量", "速度", "外卖红包",
                "老地方烧烤(横琴店)", "商家自配送", "月售300+ 起送¥18 满5免配送费");
        assertFalse(StoreNavigation.suggestions(taobaoResults));
        assertTrue(StoreNavigation.outsideStore(taobaoResults));

        ReceiptRows.Label storeCard = new ReceiptRows.Label("老地方烧烤(横琴店)", 240, 620, 660, 675);
        List<ReceiptRows.Label> rows = List.of(
                new ReceiptRows.Label("老地方烧烤", 170, 175, 420, 225),
                new ReceiptRows.Label("闪购 超值外卖送到家", 40, 285, 450, 330),
                storeCard,
                new ReceiptRows.Label("商家自配送", 940, 625, 1120, 670),
                new ReceiptRows.Label("月售300+ 起送¥18 满5免配送费", 240, 690, 770, 735));
        ReceiptRows.Label chosen = StoreNavigation.deliveryCard(rows, 1200, 2608, "老地方烧烤(横琴长隆店)", false);
        assertSame(storeCard, chosen);
    }

    @Test public void meituanHiResResultMatchesWithFeeLineEvenWithoutBadge() {
        ReceiptRows.Label storeCard = new ReceiptRows.Label("老地方烧烤(横琴长隆店)", 210, 560, 700, 610);
        List<ReceiptRows.Label> rows = List.of(
                new ReceiptRows.Label("老地方烧烤", 130, 175, 390, 225),
                new ReceiptRows.Label("综合排序", 340, 420, 520, 470),
                storeCard,
                new ReceiptRows.Label("4.7 月售4000+ 起送¥19 免配送费", 210, 650, 790, 695),
                new ReceiptRows.Label("老地方烧烤(横琴国际休闲旅游岛店)", 210, 1980, 860, 2030),
                new ReceiptRows.Label("到店", 1090, 1985, 1160, 2025));
        ReceiptRows.Label chosen = StoreNavigation.meituanTitle(rows, 1200, 2608, BBQ);
        assertNotNull(chosen);
        assertEquals("老地方烧烤(横琴长隆店)", StoreNavigation.cardName(chosen.text));
    }
}
