package com.orderlab.takeout;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure selectors for the observed order screens. Unknown screens must stop navigation. */
public final class OrderPageRules {
    public static final String TAOBAO = "taobao";
    public static final String MEITUAN = "meituan";
    public static final String UNKNOWN = "unknown";
    private static final String MEITUAN_DETAIL =
            "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity";
    private static final Pattern ORDER_TIME = Pattern.compile(
            "^下单时间\\s*[:：]?\\s*(20\\d{2})-(\\d{1,2})-(\\d{1,2})"
                    + "(?:\\s+([01]?\\d|2[0-3]):([0-5]\\d)(?::([0-5]\\d))?)?$");
    private static final Pattern PRICE_DETAILS = Pattern.compile(
            "^(?:(点击查看|点击展开|点击收起|查看|展开|收起)\\s*)?"
                    + "(付费明细|支付明细|付款明细|价格明细|费用明细|实付明细|消费明细|订单金额明细)(.*)$");
    private static final int PRICE_NONE = 0, PRICE_TITLE = 1, PRICE_COLLAPSED = 2, PRICE_EXPANDED = 3;
    private static final String VISUAL_NUMBER = "[0-9]{1,7}(?:\\.[0-9]{1,2})?(?![0-9.])";
    private static final String VISUAL_MONEY = "[+-]?\\s*(?:[¥￥]\\s*" + VISUAL_NUMBER
            + "|" + VISUAL_NUMBER + "\\s*元)";
    private static final Pattern VISUAL_PRICE_CHUNK = Pattern.compile(
            "(?:配送费用|配送费|包装费|打包费|餐盒费|商品金额|商品总额|商品总价|商品合计"
                    + "|订单实付|整单实付|实付款|实付金额|实际支付|实付|优惠金额|优惠合计"
                    + "|总优惠|红包抵扣|满减优惠|已优惠|优惠|已减|共减|已省|合计|总计)"
                    + "\\s*[:：]?\\s*[+-]?\\s*(?:[¥￥]\\s*)?" + VISUAL_NUMBER + "\\s*元?"
                    + "|" + VISUAL_MONEY);
    private static final Pattern TAOBAO_SUMMARY_PAID = Pattern.compile("实付[:：]?[¥￥Yy羊]?(" + VISUAL_NUMBER + ")");

    private OrderPageRules() { }

    public static String platform(String packageName) {
        if ("com.taobao.taobao".equals(packageName) || "me.ele".equals(packageName)) return TAOBAO;
        if ("com.sankuai.meituan".equals(packageName)
                || "com.sankuai.meituan.takeoutnew".equals(packageName)) return MEITUAN;
        return UNKNOWN;
    }

    public static boolean isList(String platform, List<String> labels, String windowClass) {
        if (!supported(platform) || labels == null || labels.isEmpty()) return false;
        // The caller must provide the CURRENT window class, not a cached previous Activity.
        if (MEITUAN.equals(platform) && MEITUAN_DETAIL.equals(windowClass)) return false;
        if (TAOBAO.equals(platform)) {
            return hasExact(labels, "全部订单") && hasFlashMarker(labels)
                    && hasTaobaoStatus(labels) && hasCurrency(labels);
        }
        // Duplicate accessibility nodes must not turn one receipt into a list of orders.
        return hasContaining(labels, "我的订单") && distinctOrderTimes(labels) >= 2;
    }

    public static boolean isDetail(String platform, List<String> labels, String windowClass) {
        if (!supported(platform)) return false;
        if (MEITUAN.equals(platform) && MEITUAN_DETAIL.equals(windowClass)) return true;
        if (labels == null || labels.isEmpty()) return false;
        if (TAOBAO.equals(platform)) {
            // TMSActivity is shared with many pages and is deliberately not a positive signal.
            if (hasListEvidence(labels) || hasPaymentAction(labels)) return false;
            boolean originalReceipt = hasField(labels, "配送费") && hasField(labels, "实付款")
                    && hasField(labels, "下单时间");
            boolean knownOrderActions = hasExact(labels, "联系商家")
                    && (hasExact(labels, "联系骑士") || hasExact(labels, "申请售后") || hasExact(labels, "再买一单"));
            boolean deliveryReceipt = hasSpecificCompletedStatus(labels)
                    && (knownOrderActions || (hasFeeField(labels) && (hasPriceHeading(labels) || hasPaidField(labels))));
            return originalReceipt || deliveryReceipt;
        }
        // No unverified fallback for Meituan WebViews or restaurant pages.
        return false;
    }

    /** Use only when Android reports the same window as a list that was already verified. */
    public static boolean isMeituanListContinuation(List<String> labels) {
        if (labels == null || distinctOrderTimes(labels) == 0) return false;
        return distinctOrderTimes(labels) >= 2 || hasExact(labels, "已完成") || hasExact(labels, "已送达")
                || hasExact(labels, "再来一单");
    }

    /** Only use after isList succeeds; a Taobao status is not a globally safe click target. */
    public static boolean isListAnchor(String platform, String label) {
        if (TAOBAO.equals(platform)) return isTaobaoRowStatus(label);
        return MEITUAN.equals(platform) && orderTimeKey(label) != null;
    }

    public static boolean isTaobaoRowStatus(String label) {
        String value = clean(label);
        return "已送达".equals(value) || "已完成".equals(value);
    }

    /** Only use on a verified detail page. Generic "more" links may leave the receipt. */
    public static boolean isDetailExpand(String label) {
        String value = clean(label);
        return "展开商品".equals(value) || "展开全部商品".equals(value)
                || "查看全部商品".equals(value) || "展开商品详情".equals(value)
                || "展开订单信息".equals(value) || "展开订单详情".equals(value);
    }

    /** An exact price-breakdown affordance, to use only inside an already verified order detail. */
    public static boolean isPriceDetails(String label) {
        int state = priceDetailsState(label);
        return state == PRICE_TITLE || state == PRICE_COLLAPSED;
    }

    /** A collapse action or explicit expanded state: do not tap it to open the breakdown again. */
    public static boolean isExpandedPriceDetails(String label) {
        return priceDetailsState(label) == PRICE_EXPANDED;
    }

    /** OCR may merge a heading and its amounts. Only known monetary chunks may follow it. */
    public static boolean isVisualPriceDetails(String label) {
        int state = visualPriceDetailsState(label);
        return state == PRICE_TITLE || state == PRICE_COLLAPSED;
    }

    public static boolean isVisualPriceDetailsExpanded(String label) {
        return visualPriceDetailsState(label) == PRICE_EXPANDED;
    }

    static boolean hasVisualPriceDetailsContext(List<String> labels) {
        return !hasListEvidence(labels) && !hasVisualNonReceiptEvidence(labels)
                && (hasVisualField(labels, "配送费用", "配送费", "包装费", "打包费", "餐盒费", "订单编号", "总优惠")
                    || labels.stream().anyMatch(OrderPageRules::hasTaobaoSummaryPaid));
    }

    static boolean isTaobaoSummaryHeading(String label) {
        String compact = clean(label).replace(" ", "");
        return !hasVisualUnsafeAction(compact)
                && compact.matches("^价格明细[^\\p{IsHan}\\p{N}]?(?:总优惠.*|实付.*)?$");
    }

    static boolean hasTaobaoSummaryPaid(String label) {
        return !taobaoSummaryPaid(label).isEmpty();
    }

    static String taobaoSummaryPaid(String label) {
        Matcher match = TAOBAO_SUMMARY_PAID.matcher(clean(label).replace(" ", ""));
        if (!match.find()) return "";
        String amount = match.group(1);
        return match.find() ? "" : amount;
    }

    static boolean isVisualExpandedChevron(String label) {
        return clean(label).matches("[\\^∧⌃▲▴︿˄↑]");
    }

    static Set<String> visualBreakdownEntries(List<String> labels) {
        Set<String> entries = new HashSet<>();
        for (String category : List.of("商品小计", "商品金额", "商品总价", "商品总额", "商品合计",
                "商品优惠", "配送优惠", "店铺满减", "平台红包", "优惠明细", "优惠合计", "配送费", "打包费", "包装费", "餐盒费")) {
            if (hasVisualField(labels, category)) entries.add(category);
        }
        return entries;
    }

    /**
     * Receipt-shaped OCR inside a Taobao order session, not independent proof of order identity.
     * The below-fold case must retain previously verified detail context: a cropped checkout can
     * otherwise look identical. Explicit checkout, list, shop or unfinished-order evidence wins.
     */
    public static boolean isVisualTaobaoReceipt(List<String> labels) {
        if (labels == null || labels.isEmpty() || hasListEvidence(labels)
                || hasVisualNonReceiptEvidence(labels)) return false;
        if (isDetail(TAOBAO, labels, null)) return true;
        boolean heading = false;
        for (String label : labels) if (visualPriceDetailsState(label) != PRICE_NONE) heading = true;
        boolean fee = hasVisualField(labels, "配送费用", "配送费", "包装费", "打包费", "餐盒费");
        boolean paid = hasVisualField(labels, "订单实付", "整单实付", "实付款", "实付金额", "实际支付", "实付");
        boolean completed = hasVisualCompletedStatus(labels);
        // Do not treat a bare short status, dish price or a price-help heading as a receipt.
        if (completed && fee && (heading || paid)) return true;
        return heading && fee && hasNumericMoneySignal(labels);
    }

    /** Establishes an order before a scroll can hide its header. */
    public static boolean isVisualTaobaoReceiptStart(List<String> labels) {
        if (labels == null || labels.isEmpty() || hasListEvidence(labels) || hasVisualNonReceiptEvidence(labels)) return false;
        if (isDetail(TAOBAO, labels, null)) return true;
        Set<String> cues = visualReceiptCues(labels);
        boolean hasActions = (cues.contains("联系商家") || cues.contains("送至"))
                && (cues.contains("联系骑士") || cues.contains("申请售后") || cues.contains("再买一单"));
        return hasVisualCompletedStatus(labels) && (hasActions || isVisualTaobaoReceipt(labels));
    }

    static Set<String> visualReceiptCues(List<String> labels) {
        Set<String> cues = new HashSet<>();
        for (String label : labels) {
            String compact = clean(label).replace(" ", "");
            for (String cue : List.of("联系商家", "联系骑士", "申请售后", "再买一单", "送至", "价格明细",
                    "付款明细", "支付明细", "费用明细", "优惠明细", "配送费", "打包费", "实付", "实付款", "商品小计", "订单编号")) {
                if (compact.length() <= 24 && compact.contains(cue)) cues.add(cue);
            }
        }
        if (hasListEvidence(labels)) cues.add("list-veto");
        if (hasVisualNonReceiptEvidence(labels)) cues.add("non-receipt-veto");
        return cues;
    }

    static boolean hasVisualCompletedStatus(List<String> labels) {
        for (String label : labels) {
            String value = clean(label).replace(" ", "");
            if (value.matches("^订单[已己巳](?:送到指定位置|送达|完成)[^\\p{L}\\p{N}]{0,3}$")) return true;
        }
        return false;
    }

    /**
     * Shape check AFTER opening a breakdown from a verified order; not proof of order identity.
     * A bare heading, advertisement, checkout page or explicitly collapsed section is insufficient.
     */
    public static boolean isVerifiedAmountsPanel(List<String> labels) {
        if (labels == null || labels.isEmpty() || hasListEvidence(labels) || hasPaymentAction(labels)) return false;
        boolean heading = false;
        for (String label : labels) {
            int state = priceDetailsState(label);
            if (state == PRICE_COLLAPSED) return false;
            if (state == PRICE_TITLE || state == PRICE_EXPANDED) heading = true;
        }
        return heading && hasReceiptChargeFields(labels);
    }

    /**
     * Post-click evidence inside an already verified order detail. Some sheets remove their heading.
     * This does not independently identify an order or authorize opening an arbitrary screen.
     */
    public static boolean hasReceiptChargeFields(List<String> labels) {
        if (labels == null || labels.isEmpty() || hasListEvidence(labels) || hasPaymentAction(labels)) return false;
        int categories = 0;
        if (hasAnyField(labels, "商品金额", "商品总额", "商品总价", "商品合计")) categories++;
        if (hasAnyField(labels, "配送费", "配送费用", "运费")) categories++;
        if (hasAnyField(labels, "包装费", "打包费", "餐盒费")) categories++;
        if (hasAnyField(labels, "优惠金额", "优惠合计", "红包抵扣", "满减优惠")) categories++;
        if (hasPaidField(labels)) categories++;
        return categories >= 2 && hasNumericMoneySignal(labels);
    }

    private static boolean hasNumericMoneySignal(List<String> labels) {
        boolean currency = hasCurrency(labels), standaloneAmount = false;
        for (String label : labels) {
            String value = clean(label);
            if (value.matches(".*[¥￥]\\s*[0-9]{1,7}(?:\\.[0-9]{1,2})?(?![0-9.]).*")
                    || value.matches(".*(?<![0-9.])[0-9]{1,7}(?:\\.[0-9]{1,2})?\\s*元.*")) return true;
            if (value.matches("[0-9]{1,7}(?:\\.[0-9]{1,2})?")) standaloneAmount = true;
        }
        return currency && standaloneAmount;
    }

    public static boolean isOrderTab(String platform, String label) {
        String value = clean(label);
        if (!supported(platform)) return false;
        if ("订单".equals(value) || "我的订单".equals(value)) return true;
        if (MEITUAN.equals(platform)) return "我的".equals(value) || "全部订单".equals(value);
        return "我的淘宝".equals(value) || "查看全部订单".equals(value) || "全部订单".equals(value)
                || "闪购未选中".equals(value) || "淘宝闪购未选中".equals(value) || "闪购".equals(value);
    }

    /** Safety check: blocks payment, order submission, and paid-membership actions. */
    public static boolean isForbiddenPaymentAction(String label) {
        String compact = clean(label).replace(" ", "");
        if (compact.isEmpty()) return false;
        return Pattern.compile("提交订单|确认支付|立即支付|去支付|确认付款|立即付款|去付款|免密支付|极速支付"
                + "|确认下单|立即下单|立即购买|下单付款|确认结算|支付并下单"
                + "|立即开通|确认开通|开通会员|立即续费|自动续费|购买神券|买券|元购买|元开通|元抢购")
                .matcher(compact).find();
    }

    /** Safe free red-envelope / promo voucher claim button after searching 11525 or 188906. */
    public static boolean isSafeCouponClaimAction(String label) {
        String compact = clean(label).replace(" ", "");
        if (compact.isEmpty() || compact.length() > 14 || isForbiddenPaymentAction(compact)) return false;
        if (compact.matches(".*[0-9]+\\s*元.*") || compact.contains("开通") || compact.contains("购买")
                || compact.contains("支付") || compact.contains("续费") || compact.contains("分享")
                || compact.contains("吃货卡")) return false;
        return compact.matches("^(?:立即领取|一键领取|免费领取|开心收下|领取红包|立即抢红包|立即领券|免费领券|领券|点击领取|马上领取|收下红包|全部领取|立即膨胀|免费膨胀|领取下单|再次领取)$");
    }

    /** Preferred search input trigger (e.g. Meituan "xxx 搜索框，点击可搜索" or Taobao "搜索栏"). */
    public static boolean isPreferredSearchBox(String label) {
        String compact = clean(label).replace(" ", "");
        if (compact.isEmpty() || compact.length() > 40 || isForbiddenPaymentAction(compact)) return false;
        if (compact.equals("搜索订单") || compact.equals("跳往搜索页")) return false;
        return compact.contains("搜索框") || compact.contains("搜索栏") || compact.endsWith("点击可搜索")
                || compact.startsWith("请输入商品") || compact.startsWith("搜索店内") || compact.startsWith("搜本店");
    }

    /** Recognizes safe search box or search-submit actions on Meituan / Taobao home & flash-sale screens. */
    public static boolean isSearchEntry(String label) {
        String compact = clean(label).replace(" ", "");
        if (compact.isEmpty() || compact.length() > 40 || isForbiddenPaymentAction(compact)) return false;
        if (compact.equals("搜索订单") || compact.equals("跳往搜索页")) return false;
        if (isPreferredSearchBox(compact)) return true;
        return compact.equals("搜索") || compact.equals("搜外卖")
                || compact.startsWith("搜索商家") || compact.startsWith("搜索商品") || compact.startsWith("搜索外卖")
                || compact.startsWith("搜索美食") || compact.startsWith("搜一搜") || compact.startsWith("请输入");
    }

    public static boolean isStoreSearchTrigger(String label) {
        String compact = clean(label).replace(" ", "");
        if (compact.isEmpty() || compact.length() > 20 || isForbiddenPaymentAction(compact)) return false;
        return compact.equals("搜索") || compact.equals("搜本店") || compact.equals("店内搜索")
                || compact.contains("搜索店内") || compact.contains("搜索商品") || compact.contains("搜商品");
    }

    public static boolean isSearchSubmit(String label) {
        String compact = clean(label).replace(" ", "");
        return "搜索".equals(compact) || "搜全网".equals(compact) || "搜本店".equals(compact);
    }

    /** Cart and specification confirmation actions inside a store page. */
    public static boolean isSafeSpecConfirmAction(String label) {
        String compact = clean(label).replace(" ", "");
        if (compact.isEmpty() || compact.length() > 12 || isForbiddenPaymentAction(compact)) return false;
        return compact.equals("选好了") || compact.equals("加入购物车") || compact.equals("加购")
                || compact.equals("确认规格") || compact.equals("选好了，加入购物车");
    }

    public static boolean isSafeCheckoutBarTrigger(String label) {
        String compact = clean(label).replace(" ", "");
        if (compact.isEmpty() || compact.length() > 14 || isForbiddenPaymentAction(compact)) return false;
        return compact.equals("去结算") || compact.startsWith("去结算(") || compact.startsWith("去结算（");
    }

    public static boolean isSafeAddToCartButton(String label) {
        String compact = clean(label).replace(" ", "");
        if (compact.isEmpty() || compact.length() > 10 || isForbiddenPaymentAction(compact)) return false;
        return compact.equals("选规格") || compact.equals("加入购物车") || compact.equals("加购")
                || compact.equals("添加") || compact.equals("增加") || compact.equals("+") || compact.equals("＋");
    }

    /** Detects Taobao's 闪购 tab so 188906 / store lookups use 闪购 rather than general e-commerce. */
    public static boolean isTaobaoFlashTabUnselected(String label) {
        String compact = clean(label).replace(" ", "");
        return "闪购".equals(compact) || "闪购,未选中".equals(compact) || "未选中,闪购,按钮".equals(compact)
                || "闪购未选中".equals(compact) || "闪购,按钮".equals(compact);
    }

    public static boolean isTaobaoFlashTabSelected(String label) {
        String compact = clean(label).replace(" ", "");
        return "闪购,已选中".equals(compact) || "已选中,闪购,按钮".equals(compact) || "闪购已选中".equals(compact);
    }

    /** Detects a live checkout/settlement preview screen where we read the final price and MUST STOP clicking. */
    public static boolean isCheckoutPreviewScreen(List<String> labels) {
        if (labels == null || labels.isEmpty() || hasListEvidence(labels)) return false;
        boolean hasCheckoutCue = false;
        boolean hasPayCue = false;
        for (String label : labels) {
            String compact = clean(label).replace(" ", "");
            if (compact.contains("确认订单") || compact.contains("提交订单") || compact.contains("去支付")
                    || compact.contains("立即支付") || compact.contains("待支付") || compact.contains("合计")
                    || compact.contains("应付") || compact.contains("预估到手") || compact.contains("共减")
                    || compact.contains("优惠后") || compact.contains("到手价") || compact.contains("店铺活动/券")) {
                hasCheckoutCue = true;
            }
            if (compact.contains("提交订单") || compact.contains("确认订单") || compact.contains("立即支付")
                    || compact.contains("去支付")) hasPayCue = true;
        }
        return hasCheckoutCue && hasPayCue && hasNumericMoneySignal(labels)
                && (hasFeeField(labels) || hasVisualField(labels, "红包", "优惠", "神券", "满减", "打包费", "配送费", "合计", "实付", "应付", "闪购红包", "美团红包"));
    }

    /** Detects a live store/menu/cart screen where dish prices & thumbnails can be read. */
    public static boolean isStoreOrDishScreen(List<String> labels) {
        if (labels == null || labels.isEmpty() || hasListEvidence(labels)) return false;
        // Exclude multi-store promo feeds and search lists from store page classification.
        for (String label : labels) {
            String compact = clean(label).replace(" ", "");
            if (compact.contains("社群福利") || compact.contains("限量叠加红包") || compact.contains("全店通用")
                    || compact.contains("综合排序") || compact.contains("红包最大") || compact.contains("销量最高")
                    || compact.contains("距离优先") || compact.contains("领券中心") || compact.contains("外卖节")
                    || compact.contains("组合红包") || compact.contains("搜索结果")) {
                return false;
            }
        }
        boolean hasMenuTab = false, hasStoreMetaTab = false, cartCue = false;
        for (String label : labels) {
            String compact = clean(label).replace(" ", "");
            if ("商品".equals(compact) || "点菜".equals(compact) || "点餐".equals(compact)
                    || compact.startsWith("点餐") || "热销".equals(compact) || "外送".equals(compact)) {
                hasMenuTab = true;
            }
            if ("评价".equals(compact) || compact.startsWith("评价") || "商家".equals(compact)
                    || "好友拼单".equals(compact) || "自取".equals(compact)) {
                hasStoreMetaTab = true;
            }
            if (compact.contains("去结算") || compact.contains("选好了") || compact.contains("起送")
                    || compact.contains("加入购物车") || compact.contains("预估配送费") || compact.contains("打包费")) {
                cartCue = true;
            }
        }
        return ((hasMenuTab && hasStoreMetaTab) || cartCue) && hasNumericMoneySignal(labels);
    }

    private static boolean supported(String platform) {
        return TAOBAO.equals(platform) || MEITUAN.equals(platform);
    }

    private static int visualPriceDetailsState(String label) {
        String value = clean(label).replaceAll("(?<=[\\p{IsHan}]) +(?=[\\p{IsHan}])", "");
        if (hasVisualUnsafeAction(value)) return PRICE_NONE;
        Matcher match = PRICE_DETAILS.matcher(value);
        if (!match.matches()) return PRICE_NONE;
        // Unknown prose, promotions and purchase actions survive removal and fail the exact parser.
        String suffix = VISUAL_PRICE_CHUNK.matcher(match.group(3)).replaceAll(" ");
        String action = match.group(1) == null ? "" : match.group(1);
        return priceDetailsState(action + match.group(2) + suffix);
    }

    private static boolean hasVisualField(List<String> labels, String... fields) {
        for (String field : fields) {
            Pattern token = Pattern.compile("(?:^|[\\s,，;；:：|])" + Pattern.quote(field)
                    + "(?=$|[\\s:：¥￥+\\-0-9])");
            for (String label : labels) {
                String value = clean(label);
                if (token.matcher(value).find() || token.matcher(value.replaceAll("(?<=\\p{IsHan}) +(?=\\p{IsHan})", "")).find()) return true;
            }
        }
        return false;
    }

    private static boolean hasVisualUnsafeAction(String label) {
        String compact = clean(label).replace(" ", "");
        return Pattern.compile("确认支付|立即支付|去支付|确认付款|立即付款|提交订单|去结算"
                + "|确认下单|立即下单|立即购买|下单付款|待付款|待支付|等待支付"
                + "|加入购物车|查看购物车|选规格").matcher(compact).find();
    }

    private static boolean hasVisualNonReceiptEvidence(List<String> labels) {
        for (String label : labels) {
            String value = clean(label), compact = value.replace(" ", "");
            if (hasVisualUnsafeAction(value) || Pattern.compile(
                    "全部订单|我的订单|搜索订单|购物车|店铺首页|店铺商品|商品分类|选购商品"
                            + "|确认订单|配送中|等待商家接单|商家已接单|订单已取消|订单已关闭")
                    .matcher(compact).find()) return true;
        }
        return hasExact(labels, "商品") && hasExact(labels, "评价") && hasExact(labels, "商家");
    }

    private static int priceDetailsState(String label) {
        Matcher match = PRICE_DETAILS.matcher(clean(label));
        if (!match.matches()) return PRICE_NONE;
        String action = match.group(1);
        boolean collapsed = action != null && action.endsWith("展开");
        boolean expanded = action != null && action.endsWith("收起");
        String suffix = match.group(3)
                .replaceAll("([>＞›»∨⌄▼▾﹀^∧⌃▲▴︿˄↑])", " $1 ")
                .replaceAll("[\\s,，、;；:：()（）\\[\\]【】]+", " ").trim();
        if (!suffix.isEmpty()) for (String raw : suffix.split(" ")) {
            String token = raw.toLowerCase(Locale.ROOT);
            if ("按钮".equals(token) || "button".equals(token)) continue;
            if (token.endsWith("按钮")) token = token.substring(0, token.length() - 2);
            switch (token) {
                case "展开": case "点击展开": case "未展开": case "可展开": case "折叠":
                case "已折叠": case "已收起": case "collapsed":
                case "∨": case "⌄": case "▼": case "▾": case "﹀": case "˅": case "v":
                    collapsed = true; break;
                case "收起": case "点击收起": case "已展开": case "expanded":
                case "^": case "∧": case "⌃": case "▲": case "▴": case "︿": case "˄": case "↑":
                    expanded = true; break;
                case ">": case "＞": case "›": case "»":
                    break;
                default: return PRICE_NONE;
            }
        }
        if (collapsed && expanded) return PRICE_NONE;
        return expanded ? PRICE_EXPANDED : collapsed ? PRICE_COLLAPSED : PRICE_TITLE;
    }

    private static boolean hasListEvidence(List<String> labels) {
        return hasExact(labels, "全部订单") || hasContaining(labels, "我的订单")
                || hasFlashMarker(labels) || distinctOrderTimes(labels) >= 2;
    }

    private static boolean hasSpecificCompletedStatus(List<String> labels) {
        return hasExact(labels, "订单已送到指定位置") || hasExact(labels, "订单已送达")
                || hasExact(labels, "订单已完成");
    }

    private static boolean hasPriceHeading(List<String> labels) {
        for (String label : labels) if (priceDetailsState(label) != PRICE_NONE) return true;
        return false;
    }

    private static boolean hasFeeField(List<String> labels) {
        return hasAnyField(labels, "配送费", "配送费用", "运费", "包装费", "打包费", "餐盒费");
    }

    private static boolean hasPaidField(List<String> labels) {
        return hasAnyField(labels, "订单实付", "整单实付", "实付款", "实付金额", "实际支付", "实付");
    }

    private static boolean hasAnyField(List<String> labels, String... fields) {
        for (String field : fields) if (hasField(labels, field)) return true;
        return false;
    }

    private static boolean hasPaymentAction(List<String> labels) {
        for (String label : labels) {
            String value = clean(label);
            if (value.matches("^(?:确认支付|立即支付|去支付|确认付款|立即付款|提交订单|去结算|确认下单|待付款|待支付)(?:$|[\\s:：¥￥0-9].*)"))
                return true;
        }
        return false;
    }

    private static boolean hasExact(List<String> labels, String expected) {
        for (String label : labels) if (expected.equals(clean(label))) return true;
        return false;
    }

    private static boolean hasContaining(List<String> labels, String text) {
        for (String label : labels) if (clean(label).contains(text)) return true;
        return false;
    }

    private static boolean hasFlashMarker(List<String> labels) {
        for (String label : labels) {
            String value = clean(label);
            if ("闪购已选中".equals(value) || "淘宝闪购已选中".equals(value)) return true;
        }
        return false;
    }

    private static boolean hasTaobaoStatus(List<String> labels) {
        for (String label : labels) if (isTaobaoRowStatus(label)) return true;
        return false;
    }

    private static boolean hasCurrency(List<String> labels) {
        for (String label : labels) {
            String value = clean(label);
            if (value.contains("¥") || value.contains("￥")) return true;
        }
        return false;
    }

    private static boolean hasField(List<String> labels, String field) {
        for (String label : labels) {
            String value = clean(label);
            if (field.equals(value)) return true;
            if (value.startsWith(field) && value.length() > field.length()) {
                char next = value.charAt(field.length());
                if (next == ':' || next == '：' || next == ' ' || next == '¥' || next == '￥'
                        || (next >= '0' && next <= '9')) return true;
            }
        }
        return false;
    }

    private static int distinctOrderTimes(List<String> labels) {
        Set<String> times = new HashSet<>();
        for (String label : labels) {
            String key = orderTimeKey(label);
            if (key != null) times.add(key);
        }
        return times.size();
    }

    private static String orderTimeKey(String label) {
        Matcher match = ORDER_TIME.matcher(clean(label));
        if (!match.matches()) return null;
        try {
            LocalDate date = LocalDate.of(Integer.parseInt(match.group(1)),
                    Integer.parseInt(match.group(2)), Integer.parseInt(match.group(3)));
            if (match.group(4) == null) return date.toString();
            return date + "T" + Integer.parseInt(match.group(4)) + ":" + match.group(5)
                    + ":" + (match.group(6) == null ? "00" : match.group(6));
        } catch (DateTimeException | NumberFormatException invalidDate) {
            return null;
        }
    }

    private static String clean(String value) {
        return value == null ? "" : value.replaceAll("[\\s\\u00a0\\u3000]+", " ").trim();
    }
}
