package com.orderlab.takeout;

import org.junit.Test;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class PromoCodeCatalogTest {
    @Test public void onlyMeituan11525AndTaobao188906StackableCodesAreRetained() {
        List<PromoCodeCatalog.PromoEntry> defaults = PromoCodeCatalog.defaultEntries();
        assertEquals(2, defaults.size());

        PromoCodeCatalog.PromoEntry mt = defaults.get(0);
        assertEquals(OrderAnalysis.MEITUAN, mt.platform);
        assertEquals("11525", mt.code);
        assertTrue(mt.category.defaultStackable);

        PromoCodeCatalog.PromoEntry tb = defaults.get(1);
        assertEquals(OrderAnalysis.TAOBAO_ELEME, tb.platform);
        assertEquals("188906", tb.code);
        assertTrue(tb.category.defaultStackable);

        assertTrue(PromoCodeCatalog.isAllowedCode(OrderAnalysis.MEITUAN, "11525"));
        assertTrue(PromoCodeCatalog.isAllowedCode(OrderAnalysis.TAOBAO_ELEME, "188906"));
        assertFalse(PromoCodeCatalog.isAllowedCode(OrderAnalysis.MEITUAN, "23368"));
        assertFalse(PromoCodeCatalog.isAllowedCode(OrderAnalysis.TAOBAO_ELEME, "51947"));
    }

    @Test public void voucherParserExtractsSplitTwoLineStackVoucherAndRejectsMembershipCards() {
        PromoCodeCatalog.PromoEntry tb = PromoCodeCatalog.defaultEntries().get(1);

        // Matches real Taobao 188906 "选择店铺活动/券" screenshot layout: "¥7" on one line, "满28可用" on next line
        PromoCodeCatalog.ClaimedVoucher splitCard = PromoCodeCatalog.parseVoucherFromScreen(
                Arrays.asList("店铺券 可选1张", "¥7", "满28可用", "[叠红包]老地方烧烤", "已选1种优惠，可减 ¥7"),
                tb, 1000L);
        assertNotNull(splitCard);
        assertEquals(2800L, splitCard.thresholdFen);
        assertEquals(700L, splitCard.discountFen);
        assertTrue(splitCard.stackable);
        assertTrue(splitCard.verifiedOnScreen);

        // Rejects paid membership / 吃货卡 promotions
        assertNull(PromoCodeCatalog.parseVoucherFromScreen(
                Arrays.asList("30元超级吃货卡 本单立减¥15.5", "购卡后立减15.5元", "9.9元购买神券包 满20减15"),
                tb, 1000L));
    }

    @Test public void positionedParserHandlesMeituan11525ColumnsAndTaobao188906StoreScope() {
        PromoCodeCatalog.PromoEntry mt = PromoCodeCatalog.defaultEntries().get(0);
        PromoCodeCatalog.PromoEntry tb = PromoCodeCatalog.defaultEntries().get(1);

        // Matches real Meituan 11525 4-column card layout: ¥13/满28, ¥15/满38, ¥17/满48, ¥19/满58
        List<ReceiptRows.Label> mtRows = Arrays.asList(
                new ReceiptRows.Label("¥13", 100, 680, 260, 760),
                new ReceiptRows.Label("¥15", 370, 680, 530, 760),
                new ReceiptRows.Label("¥17", 640, 680, 800, 760),
                new ReceiptRows.Label("¥19", 910, 680, 1070, 760),
                new ReceiptRows.Label("满28元可用", 90, 770, 270, 820),
                new ReceiptRows.Label("满38元可用", 360, 770, 540, 820),
                new ReceiptRows.Label("满48元可用", 630, 770, 810, 820),
                new ReceiptRows.Label("满58元可用", 900, 770, 1080, 820),
                new ReceiptRows.Label("28-13券", 100, 1180, 260, 1230));
        PromoCodeCatalog.ClaimedVoucher for32 = PromoCodeCatalog.parseVoucherFromPositionedLabels(
                mtRows, 1200, mt, "", 3200L, 5000L);
        assertNotNull(for32);
        assertEquals(2800L, for32.thresholdFen);
        assertEquals(1300L, for32.discountFen);

        PromoCodeCatalog.ClaimedVoucher for42 = PromoCodeCatalog.parseVoucherFromPositionedLabels(
                mtRows, 1200, mt, "", 4200L, 5000L);
        assertNotNull(for42);
        assertEquals(3800L, for42.thresholdFen);
        assertEquals(1500L, for42.discountFen);

        // Matches real Taobao 188906 store list: 老地方烧烤 has 7元店铺红包 while 大三元 below has ¥17
        List<ReceiptRows.Label> tbRows = Arrays.asList(
                new ReceiptRows.Label("老地方烧烤(横琴店)", 270, 780, 750, 840),
                new ReceiptRows.Label("7元店铺红包", 630, 910, 860, 960),
                new ReceiptRows.Label("¥14", 930, 1060, 1060, 1130),
                new ReceiptRows.Label("满28元可用", 890, 1140, 1090, 1185),
                new ReceiptRows.Label("大三元·海鲜·烧烤大...", 270, 2060, 810, 2120),
                new ReceiptRows.Label("¥17", 930, 2320, 1060, 2390),
                new ReceiptRows.Label("满40元可用", 890, 2400, 1090, 2445));
        PromoCodeCatalog.ClaimedVoucher storeScoped = PromoCodeCatalog.parseVoucherFromPositionedLabels(
                tbRows, 1200, tb, "老地方烧烤(積琴店)", 3200L, 5000L);
        assertNotNull(storeScoped);
        assertEquals(700L, storeScoped.discountFen);
        assertTrue(storeScoped.note.contains("老地方烧烤"));

        // OrderPageRules search & claim guards
        assertTrue(OrderPageRules.isPreferredSearchBox("海里鲜1号码头 搜索框，点击可搜索"));
        assertTrue(OrderPageRules.isSafeCouponClaimAction("再次领取"));
        assertFalse(OrderPageRules.isSafeCouponClaimAction("确定"));
    }

    @Test public void promoEntryRoundTripsCleanlyThroughSimpleJson() {
        PromoCodeCatalog.PromoEntry original = PromoCodeCatalog.defaultEntries().get(1)
                .withVoucher(new PromoCodeCatalog.ClaimedVoucher(2800L, 700L, true, true, 12345L, "满28叠减7"));
        String json = SimpleJson.stringify(original.toMap());
        PromoCodeCatalog.PromoEntry restored = PromoCodeCatalog.PromoEntry.fromMap(SimpleJson.parseObject(json));
        assertNotNull(restored);
        assertEquals("188906", restored.code);
        assertNotNull(restored.claimedVoucher);
        assertEquals(700L, restored.claimedVoucher.discountFen);
        assertEquals(2800L, restored.claimedVoucher.thresholdFen);
        assertTrue(restored.claimedVoucher.stackable);
    }
}
