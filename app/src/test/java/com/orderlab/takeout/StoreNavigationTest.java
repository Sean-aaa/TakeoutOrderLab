package com.orderlab.takeout;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class StoreNavigationTest {
    private static final String STORE = "西贡码头·越南餐厅(彩虹苑店)";

    @Test public void onlyTheHeaderConfirmsDishInput() {
        String q = "手工鲜虾米纸卷";
        ReceiptRows.Label history = new ReceiptRows.Label(q, 30, 850, 372, 910);
        ReceiptRows.Label field = new ReceiptRows.Label(q, 150, 115, 520, 172);
        assertFalse(StoreNavigation.queryVisible(List.of(history), 2100, q));
        assertFalse(StoreNavigation.queryVisible(List.of(field), 2100, "西贡码头"));
        assertTrue(StoreNavigation.queryVisible(List.of(history, field), 2100, q));
    }

    @Test public void deliveryPromotionCannotReplaceStoreName() {
        assertEquals("", StoreNavigation.keyword("专人直送悦享赠送"));
        assertEquals("", StoreNavigation.keyword("专人直送优享配送"));
    }

    @Test public void rejectRepeatedPortionsInLivePriceChecks() {
        assertTrue(StoreNavigation.multiplePortions(List.of("手工鲜虾米纸卷", "x2")));
        assertTrue(StoreNavigation.multiplePortions(List.of("× 3")));
        assertFalse(StoreNavigation.multiplePortions(List.of("×1", "共2件", "特辣", "¥0")));
    }

    @Test public void distinguishTwoPaidDishesFromFreeOptions() {
        ReceiptRows.Label a = new ReceiptRows.Label("芒果糯米饭", 215, 440, 455, 490);
        ReceiptRows.Label b = new ReceiptRows.Label("手工鲜虾米纸卷", 215, 700, 580, 750);
        ReceiptRows.Label amount = new ReceiptRows.Label("¥42", 880, 440, 1000, 490);
        assertTrue(ReceiptRows.hasMultiplePricedItems(List.of(a, b, amount,
                new ReceiptRows.Label("¥76", 880, 700, 1000, 750)), 1080));
        assertFalse(ReceiptRows.hasMultiplePricedItems(List.of(a, b, amount,
                new ReceiptRows.Label("¥0", 880, 700, 1000, 750)), 1080));
    }

    @Test public void deliveryBadgesNeverBecomeSearchTerms() {
        for (String s : List.of("专人直送", "专人直送 >", "商家自配", "美团专送", "当前门店", "闪购", "配送费", "查找“西贡码头”")) {
            assertEquals(s, "", LivePriceQuoteParser.searchKeywordForMerchant(s));
        }
    }

    @Test public void badgeAndBranchAreNotPartOfTheSearchQuery() {
        assertEquals("西贡码头", LivePriceQuoteParser.searchKeywordForMerchant("闪购 西贡码头·越南餐厅（彩虹苑店） 商家自配 >"));
        assertEquals("大三元", LivePriceQuoteParser.searchKeywordForMerchant("闪 购 大三元·海鲜·烧烤大排档（横琴店）"));
        assertEquals("老地方烧烤", LivePriceQuoteParser.searchKeywordForMerchant("美团外卖 老地方烧烤(横琴店) 专人直送"));
    }

    @Test public void branchConflictBeatsSharedBrand() {
        assertTrue(StoreNavigation.matches(STORE, "西贡码头（彩虹苑店）"));
        assertTrue(StoreNavigation.matches(STORE, "西贡码头越南餐厅"));
        assertFalse(StoreNavigation.matches(STORE, "西贡码头(其他店)"));
        assertFalse(StoreNavigation.matches(STORE, "码头"));
    }

    @Test public void suggestionTapCannotAuthorizeDishSearch() {
        List<String> suggestion = List.of("手工鲜虾米纸卷", "闪购 超值外卖送到家", "西贡码头越南餐厅",
                "约4个结果", "西贡码头", "约4个结果", "查找“西贡码头”");
        assertTrue(StoreNavigation.suggestions(suggestion));
        assertFalse(StoreNavigation.confirmsStore(suggestion, STORE, true));
        assertFalse(StoreNavigation.dishField(suggestion, true, true));
    }

    @Test public void promotionAndSearchCardsAreNotMenus() {
        for (String s : List.of("综合排序", "红包最大", "社群福利", "搜索结果", "距离优先")) {
            assertFalse(StoreNavigation.confirmsStore(List.of(s, STORE, "起送¥20", "点餐", "评价"), STORE, true));
        }
        assertFalse(StoreNavigation.confirmsStore(List.of(STORE, "¥20起送", "免配送费", "月售300"), STORE, true));
    }

    @Test public void requireMenuAndTargetEvidence() {
        assertTrue(StoreNavigation.confirmsStore(List.of(STORE, "点餐", "评价999", "商家"), STORE, false));
        List<String> anonymousMenu = List.of("点菜", "评价", "去结算", "¥32");
        assertFalse(StoreNavigation.confirmsStore(anonymousMenu, STORE, false));
        assertTrue(StoreNavigation.confirmsStore(anonymousMenu, STORE, true));
        assertFalse(StoreNavigation.confirmsStore(List.of("西贡码头(南区店)", "点菜", "评价", "去结算"), STORE, true));
    }

    @Test public void onlyUseSearchFieldsOpenedFromConfirmedMenus() {
        List<String> inStore = List.of("想吃什么搜一搜", "本店热销榜", "搜索");
        assertFalse(StoreNavigation.dishField(inStore, false, true));
        assertFalse(StoreNavigation.dishField(inStore, true, false));
        assertTrue(StoreNavigation.dishField(inStore, true, true));
        assertFalse(StoreNavigation.dishField(List.of("热门搜索", "搜索"), true, true));
        assertTrue(StoreNavigation.dishField(List.of("搜索店内商品"), true, true));
    }

    @Test public void ignoreDeliveryLabelCloserThanTheStoreHeading() {
        List<ReceiptRows.Label> boxes = List.of(
                new ReceiptRows.Label("闪购", 30, 400, 121, 450),
                new ReceiptRows.Label("西贡码头·越南餐厅", 127, 400, 520, 450),
                new ReceiptRows.Label("（彩虹苑店）", 525, 400, 754, 450),
                new ReceiptRows.Label("专人直送 >", 50, 458, 242, 508),
                new ReceiptRows.Label("手工鲜虾米纸卷", 220, 540, 610, 589),
                new ReceiptRows.Label("¥24", 900, 540, 999, 589));
        ReceiptRows.CheckoutSnapshot snap = ReceiptRows.extractCheckoutHeaderAndDish(boxes, 1080);
        assertEquals(STORE, snap.merchant);
        assertEquals("手工鲜虾米纸卷", snap.dishName);
    }
}
