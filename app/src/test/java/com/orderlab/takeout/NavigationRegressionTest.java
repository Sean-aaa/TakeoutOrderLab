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
}
