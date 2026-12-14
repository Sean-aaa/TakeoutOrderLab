package com.orderlab.takeout;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Offline, conservative receipt-text analysis. No network, account, file or device access. */
public final class OrderAnalysis {
    private static final int MAX_RECENT_ORDERS_PER_PLATFORM = 30;
    public static final String TAOBAO_ELEME = "淘宝闪购/饿了么";
    public static final String MEITUAN = "美团";
    public static final String UNKNOWN = "未知来源";
    private static final String AMOUNT = "([0-9]{1,7}(?:\\.[0-9]{1,2})?)(?![.0-9])";
    private static final Pattern ORDER_ID = Pattern.compile("(?:订单(?:编号|号码|号|编码)|交易(?:单号|编号)|order\\s*(?:id|no\\.?))\\s*[:：]?\\s*([A-Za-z0-9][A-Za-z0-9 _-]{2,79})", Pattern.CASE_INSENSITIVE);
    private static final Pattern MERCHANT = Pattern.compile("^(?:商家|店铺|门店|商户|品牌)\\s*[:：]\\s*(.+)$");
    private static final Pattern DATE = Pattern.compile("(20[0-9]{2}|19[0-9]{2})[-/年](0?[1-9]|1[0-2])[-/月](0?[1-9]|[12][0-9]|3[01])日?");
    private static final Pattern QUANTITY = Pattern.compile("(?:数量\\s*[:：]?\\s*|[×xX*]\\s*)([0-9]{1,4})(?![0-9])");
    private static final Pattern ITEM_NAME = Pattern.compile("^(?:菜名|商品名|商品名称|菜品|餐品|商品|名称)\\s*[:：]\\s*");
    private static final Pattern ITEM_PAID = Pattern.compile("(?:单品实付|商品实付|菜品实付|餐品实付|明细实付|单项实付|该项实付|行实付)\\s*[:：]?\\s*[¥￥]?\\s*" + AMOUNT);
    private static final Pattern ITEM_DETAIL_PRICE = Pattern.compile("明细价\\s*[:：]\\s*[¥￥]?\\s*" + AMOUNT);
    private static final Pattern MONEY = Pattern.compile("[¥￥]\\s*" + AMOUNT + "|" + AMOUNT + "\\s*元");
    private static final Pattern ORDER_PAID = Pattern.compile("^(?:订单实付|整单实付|实付款|实际支付|实付|支付金额|合计|总计)\\s*[:：]?\\s*[¥￥]?\\s*" + AMOUNT);
    private static final Pattern DELIVERY = Pattern.compile("^(?:配送费|配送费用|运费)\\s*[:：]?\\s*[¥￥]?\\s*" + AMOUNT);
    private static final Pattern PACKING = Pattern.compile("^(?:打包费|包装费|餐盒费)\\s*[:：]?\\s*[¥￥]?\\s*" + AMOUNT);
    private static final Pattern OPTIONS = Pattern.compile("^套餐选菜\\s*[:：]\\s*(.{1,160})$");
    private static final Pattern FINANCIAL = Pattern.compile("^(?:订单|交易|实付|实际支付|支付金额|合计|总计|小计|商品总额|商品金额|商品合计|配送费|运费|打包费|包装费|餐盒费|优惠|红包|满减|折扣|退款|退单|状态|日期|下单时间|送达时间|收货|来源|平台|商家|店铺|门店|商户|品牌|备注|联系|电话|地址|餐具|套餐选菜)");

    private OrderAnalysis() { }

    public static final class Capture {
        public final String id, text, sourceHint;
        public Capture(String id, String text, String sourceHint) {
            this.id = id == null ? "" : id;
            this.text = text == null ? "" : text;
            this.sourceHint = sourceHint == null ? "" : sourceHint;
        }
        public Capture(String id, String text) { this(id, text, ""); }
    }

    public static final class Report {
        public final List<Order> orders;
        public final List<ItemSummary> itemSummaries;
        public final List<String> warnings;
        public final int inputCount, duplicateCount, reviewCount;
        private Report(List<Order> orders, List<ItemSummary> summaries, List<String> warnings, int inputCount, int duplicates) {
            this.orders = immutable(orders);
            this.itemSummaries = immutable(summaries);
            this.warnings = immutable(warnings);
            this.inputCount = inputCount;
            this.duplicateCount = duplicates;
            int count = 0;
            for (Order order : orders) if (order.needsReview) count++;
            this.reviewCount = count;
        }
    }

    public static final class Order {
        public final String orderId, merchant, date, source, sourceRaw;
        public final List<String> captureIds, reviewReasons;
        public final List<Item> items;
        public final Long orderPaidFen, deliveryFeeFen, packingFeeFen;
        public final boolean refunded, cancelled, needsReview;
        private Order(Parsed p) {
            orderId = p.orderId; merchant = p.merchant; date = p.date;
            source = p.source; sourceRaw = String.join("、", p.sourceLabels);
            captureIds = immutable(new ArrayList<>(p.captureIds));
            orderPaidFen = p.orderPaid; deliveryFeeFen = p.delivery; packingFeeFen = p.packing;
            refunded = p.refunded; cancelled = p.cancelled;
            List<Item> result = new ArrayList<>();
            for (ParsedItem item : p.items) {
                String reason = item.reason;
                if (p.refunded) reason = "退款订单保守排除";
                else if (p.cancelled) reason = "取消或未支付订单不统计";
                else if (p.identityUnsafe) reason = "订单身份或明细冲突，需复核";
                if (reason.isEmpty() && item.paid == null) reason = "明细价格未显示";
                if (reason.isEmpty() && item.quantity < 1) reason = "数量不明确";
                if (!reason.isEmpty()) p.reasons.add(item.name + "：" + reason);
                result.add(new Item(item, reason));
            }
            if (result.isEmpty()) p.reasons.add("没有识别到可靠菜品明细，请复核截图或输入明细");
            items = immutable(result);
            reviewReasons = immutable(new ArrayList<>(p.reasons));
            needsReview = !reviewReasons.isEmpty();
        }
    }

    public static final class Item {
        public final String name, options, priceBasis, exclusionReason;
        public final int quantity;
        /** Total paid for this item row, not the whole order and not a multiplied unit price. */
        public final Long paidFen;
        public final Long detailPriceFen;
        public final boolean includedInSummary;
        private Item(ParsedItem p, String reason) {
            name = p.name; options = p.options; quantity = p.quantity; paidFen = p.paid; detailPriceFen = p.detailPrice;
            priceBasis = p.basis; exclusionReason = reason;
            includedInSummary = reason.isEmpty() && paidFen != null && quantity > 0;
        }
    }

    public static final class ItemSummary {
        public final String name, merchant, source;
        public final int quantity, orderCount;
        public final long totalPaidFen, averageUnitPriceFen, minUnitPriceFen, maxUnitPriceFen;
        private ItemSummary(Aggregate a) {
            name = a.name; merchant = a.merchant; source = a.source;
            quantity = a.quantity; orderCount = a.orders.size(); totalPaidFen = a.total;
            averageUnitPriceFen = divide(a.total, a.quantity);
            minUnitPriceFen = a.minimum; maxUnitPriceFen = a.maximum;
        }
    }

    /** Each image is parsed independently. Only a matching explicit identity can remove duplicates. */
    public static Report analyze(List<Capture> captures) {
        if (captures == null) captures = Collections.emptyList();
        Map<String, Parsed> unique = new LinkedHashMap<>();
        Map<String, Parsed> unknownIdentities = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        int duplicates = 0, index = 0;
        for (Capture capture : captures) {
            if (capture == null) { warnings.add("第 " + (++index) + " 个输入为空，已跳过"); continue; }
            Parsed next = parse(capture, ++index);
            String identity = identity(next);
            String key = identity.isEmpty() ? "capture:" + index : identity;
            if (unique.containsKey(key)) {
                merge(unique.get(key), next); duplicates++;
            } else unique.put(key, next);
            if (!next.orderId.isEmpty() && !next.merchant.isEmpty()) {
                String partial = canonical(next.merchant) + "|" + next.orderId;
                Parsed earlier = unknownIdentities.get(partial);
                if (earlier != null && !earlier.source.equals(next.source)
                        && (UNKNOWN.equals(earlier.source) || UNKNOWN.equals(next.source))) {
                    earlier.identityUnsafe = next.identityUnsafe = true;
                    earlier.reasons.add("同号订单来源不明确，未自动合并");
                    next.reasons.add("同号订单来源不明确，未自动合并");
                }
                unknownIdentities.put(partial, next);
            }
        }
        List<Order> orders = new ArrayList<>();
        for (Parsed p : unique.values()) orders.add(new Order(p));
        orders.sort(Comparator.comparing((Order o) -> o.date).reversed());
        Map<String, Integer> perPlatform = new LinkedHashMap<>();
        List<Order> retained = new ArrayList<>();
        boolean truncated = false;
        for (Order order : orders) {
            int seen = perPlatform.getOrDefault(order.source, 0);
            if (seen < MAX_RECENT_ORDERS_PER_PLATFORM) {
                perPlatform.put(order.source, seen + 1);
                retained.add(order);
            } else {
                truncated = true;
            }
        }
        if (truncated) {
            orders = retained;
            warnings.add("每个平台只统计排序后的前 30 单，日期不明的订单排在最后。");
        }
        Map<String, Aggregate> totals = new LinkedHashMap<>();
        for (Order order : orders) for (Item item : order.items) {
            if (!item.includedInSummary) continue;
            String key = order.source + "|" + canonical(order.merchant) + "|" + canonical(item.name);
            Aggregate a = totals.get(key);
            if (a == null) { a = new Aggregate(item.name, order.merchant, order.source); totals.put(key, a); }
            a.quantity += item.quantity; a.total += item.paidFen;
            long unit = divide(item.paidFen, item.quantity);
            a.minimum = Math.min(a.minimum, unit); a.maximum = Math.max(a.maximum, unit);
            a.orders.add(order);
        }
        List<ItemSummary> summaries = new ArrayList<>();
        for (Aggregate a : totals.values()) summaries.add(new ItemSummary(a));
        summaries.sort(Comparator.comparing((ItemSummary s) -> s.name).thenComparing(s -> s.source).thenComparing(s -> s.merchant));
        if (duplicates > 0) warnings.add("已按明确订单号、商家与来源品牌合并 " + duplicates + " 张重复截图；没有按截图位置拼接订单。");
        for (Order order : orders) if (order.needsReview) { warnings.add("有订单需要复核；未显示或不可靠的明细价格不会计入均价。"); break; }
        return new Report(orders, summaries, warnings, captures.size(), duplicates);
    }

    public static String money(Long fen) {
        return fen == null ? "未显示" : "¥" + BigDecimal.valueOf(fen, 2).setScale(2).toPlainString();
    }

    private static Parsed parse(Capture input, int index) {
        Parsed out = new Parsed();
        out.captureIds.add(input.id.isEmpty() ? "capture-" + index : input.id);
        String normalized = Normalizer.normalize(input.text, Normalizer.Form.NFKC).replace('\r', '\n');
        String[] lines = normalized.split("\\n+");
        source(out, normalized, input.sourceHint);
        Set<String> ids = new LinkedHashSet<>(), merchants = new LinkedHashSet<>();
        List<String> trimmed = new ArrayList<>();
        for (String value : lines) {
            String line = value.trim(); if (line.isEmpty()) continue; trimmed.add(line);
            Matcher id = ORDER_ID.matcher(line);
            while (id.find()) ids.add(id.group(1).replaceAll("\\s", "").toUpperCase(Locale.ROOT));
            Matcher merchant = MERCHANT.matcher(line);
            if (merchant.matches()) merchants.add(merchant.group(1).trim());
            Matcher date = DATE.matcher(line);
            if (out.date.isEmpty() && date.find()) {
                try { out.date = LocalDate.of(Integer.parseInt(date.group(1)), Integer.parseInt(date.group(2)), Integer.parseInt(date.group(3))).toString(); }
                catch (RuntimeException ignored) { out.reasons.add("日期无法确认"); }
            }
            // Any refund, including partial/pending/rejected refund, is deliberately excluded.
            if (line.contains("退款") || line.contains("退单") || line.toLowerCase(Locale.ROOT).contains("refund")) out.refunded = true;
            if (line.contains("已取消") || line.contains("订单取消") || line.contains("交易关闭") || line.contains("待付款") || line.contains("待支付")) out.cancelled = true;
            Matcher paid = ORDER_PAID.matcher(line);
            if (paid.find()) out.orderPaid = mergeAmount(out, out.orderPaid, amount(paid.group(1)), "整单实付");
            Matcher fee = DELIVERY.matcher(line);
            if (fee.find()) out.delivery = mergeAmount(out, out.delivery, amount(fee.group(1)), "配送费");
            Matcher packing = PACKING.matcher(line);
            if (packing.find()) out.packing = mergeAmount(out, out.packing, amount(packing.group(1)), "打包费");
        }
        if (ids.size() == 1) out.orderId = ids.iterator().next();
        else { out.identityUnsafe = true; out.reasons.add(ids.isEmpty() ? "订单号未显示，无法可靠去重" : "一张截图包含多个订单号，未拼接菜品与价格"); }
        if (merchants.size() == 1) out.merchant = merchants.iterator().next();
        else { out.identityUnsafe = true; out.reasons.add(merchants.isEmpty() ? "商家未明确显示，需复核" : "一张截图包含多个商家，需分别核对"); }
        for (int i = 0; i < trimmed.size(); i++) {
            String line = trimmed.get(i);
            if (FINANCIAL.matcher(line).find()) continue;
            ParsedItem item = parseItemLine(line);
            if (item != null) {
                // Explicit, contiguous field blocks are allowed, but never across captures.
                if (item.quantity == 0 && ITEM_NAME.matcher(line).find() && i + 1 < trimmed.size()
                        && trimmed.get(i + 1).matches("(?:数量\\s*[:：]?|[×xX*])\\s*[0-9]{1,4}")) {
                    item.quantity = quantity(trimmed.get(++i));
                    if (i + 1 < trimmed.size()) {
                        Matcher value = ITEM_PAID.matcher(trimmed.get(i + 1));
                        if (value.matches()) { item.paid = amount(value.group(1)); item.basis = "明确单品实付"; i++; }
                        else if (item.quantity == 1 && standaloneMoney(trimmed.get(i + 1)) != null) {
                            item.paid = standaloneMoney(trimmed.get(++i)); item.basis = "单菜单数量明细价";
                        }
                    }
                }
                if (i + 1 < trimmed.size()) {
                    Matcher options = OPTIONS.matcher(trimmed.get(i + 1));
                    if (options.matches()) { item.options = options.group(1); i++; }
                }
                out.items.add(item); continue;
            }
            if (safeName(line) && i + 2 < trimmed.size()
                    && trimmed.get(i + 1).matches("[×xX*]\\s*1")
                    && standaloneMoney(trimmed.get(i + 2)) != null) {
                ParsedItem triple = new ParsedItem(line, 1, standaloneMoney(trimmed.get(i + 2)), "单菜单数量明细价");
                out.items.add(triple); i += 2;
            }
        }
        for (ParsedItem item : out.items) {
            if (item.quantity < 1) item.reason = "数量未明确显示";
            if (item.paid == null && item.reason.isEmpty()) item.reason = "明细价格未显示或含多个不明确价格";
            if (item.paid != null && "单菜单数量明细价".equals(item.basis) && out.orderPaid != null) {
                long lowerBound = item.paid + (out.delivery == null ? 0 : out.delivery);
                if (lowerBound > out.orderPaid) {
                    item.reason = "明细价与整单实付存在折扣歧义，需复核"; item.paid = null;
                }
            }
        }
        return out;
    }

    private static ParsedItem parseItemLine(String line) {
        Matcher prefix = ITEM_NAME.matcher(line), count = QUANTITY.matcher(line), paid = ITEM_PAID.matcher(line);
        boolean explicitName = prefix.find(), hasCount = count.find(), hasPaid = paid.find();
        if (!explicitName && !hasCount) return null;
        int start = explicitName ? prefix.end() : 0;
        int end = line.length();
        if (hasCount) end = Math.min(end, count.start());
        if (hasPaid) end = Math.min(end, paid.start());
        Matcher price = MONEY.matcher(line); if (price.find()) end = Math.min(end, price.start());
        int hidden = line.indexOf("明细价格未显示"); if (hidden >= 0) end = Math.min(end, hidden);
        String name = end >= start ? line.substring(start, end).replaceAll("[\\s:：|·]+$", "").trim() : "";
        if (!safeName(name)) return null;
        int qty = hasCount ? validQuantity(count.group(1)) : 0;
        Long value = hasPaid ? amount(paid.group(1)) : null;
        String basis = hasPaid ? "明确单品实付" : "未确认";
        if (hasPaid && paid.find()) { value = null; basis = "未确认"; }
        boolean invalidPaidField = line.matches(".*(?:单品实付|商品实付|菜品实付|餐品实付|明细实付|单项实付|该项实付|行实付).*") && !hasPaid;
        boolean negativeMoney = line.matches(".*(?:[-−]\\s*[¥￥]|[¥￥]\\s*[-−]).*");
        boolean hasDetailPriceLabel = line.contains("明细价:") || line.contains("明细价：");
        if (!hasPaid && !hasDetailPriceLabel && !invalidPaidField && !negativeMoney && hasCount && qty == 1 && !line.matches(".*(?:原价|划线价|折前|优惠前|参考价|单价|起售|起送).*")) {
            List<Long> values = prices(line);
            if (values.size() == 1) { value = values.get(0); basis = "单菜单数量明细价"; }
        }
        ParsedItem item = new ParsedItem(name, qty, value, basis);
        Matcher listed = ITEM_DETAIL_PRICE.matcher(line);
        if (listed.find()) item.detailPrice = amount(listed.group(1));
        if (negativeMoney) { item.paid = null; item.reason = "负数金额含义不明确，需复核"; }
        if (!hasPaid && qty > 1 && !prices(line).isEmpty()) item.reason = "多份菜品无法确定显示的是单价还是行实付";
        return item;
    }

    private static void source(Parsed out, String body, String hint) {
        Set<String> detected = new LinkedHashSet<>();
        String haystack = (body + "\n" + hint).toLowerCase(Locale.ROOT);
        if (haystack.contains("淘宝") || haystack.contains("taobao")) { detected.add(TAOBAO_ELEME); out.sourceLabels.add("淘宝闪购"); }
        if (haystack.contains("饿了么") || haystack.contains("eleme") || haystack.contains("me.ele")) { detected.add(TAOBAO_ELEME); out.sourceLabels.add("饿了么"); }
        if (haystack.contains("美团") || haystack.contains("meituan")) { detected.add(MEITUAN); out.sourceLabels.add(MEITUAN); }
        if (detected.size() == 1) out.source = detected.iterator().next();
        else {
            out.source = UNKNOWN; out.identityUnsafe = true;
            out.reasons.add(detected.isEmpty() ? "来源未知，请用户确认平台" : "识别出多个平台来源，请用户复核");
        }
    }

    private static String identity(Parsed p) {
        return p.orderId.isEmpty() || p.merchant.isEmpty() || UNKNOWN.equals(p.source) ? ""
                : p.source + "|" + canonical(p.merchant) + "|" + p.orderId;
    }

    private static void merge(Parsed target, Parsed next) {
        target.captureIds.addAll(next.captureIds); target.sourceLabels.addAll(next.sourceLabels);
        target.refunded |= next.refunded; target.cancelled |= next.cancelled;
        target.identityUnsafe |= next.identityUnsafe; target.reasons.addAll(next.reasons);
        target.orderPaid = mergeAmount(target, target.orderPaid, next.orderPaid, "整单实付");
        target.delivery = mergeAmount(target, target.delivery, next.delivery, "配送费");
        target.packing = mergeAmount(target, target.packing, next.packing, "打包费");
        if (target.date.isEmpty()) target.date = next.date;
        else if (!next.date.isEmpty() && !target.date.equals(next.date)) {
            target.identityUnsafe = true; target.reasons.add("同号订单日期不同，需复核");
        }
        if (target.items.isEmpty()) target.items.addAll(next.items);
        else if (!next.items.isEmpty() && !itemFingerprint(target.items).equals(itemFingerprint(next.items))) {
            target.identityUnsafe = true;
            target.reasons.add("同号订单菜品、数量或价格不一致；未拼接错位截图");
        }
    }

    private static List<String> itemFingerprint(List<ParsedItem> items) {
        List<String> result = new ArrayList<>();
        for (ParsedItem item : items) result.add(canonical(item.name) + "|" + item.quantity + "|" + item.paid + "|" + item.detailPrice + "|" + item.basis + "|" + item.reason + "|" + canonical(item.options));
        Collections.sort(result); return result;
    }

    private static Long mergeAmount(Parsed out, Long old, Long next, String label) {
        if (old == null) return next;
        if (next == null || old.equals(next)) return old;
        out.identityUnsafe = true; out.reasons.add(label + "出现多个不同金额，需复核"); return null;
    }

    private static Long standaloneMoney(String line) {
        if (!line.matches("(?:[¥￥]\\s*[0-9]{1,7}(?:\\.[0-9]{1,2})?|[0-9]{1,7}(?:\\.[0-9]{1,2})?\\s*元)")) return null;
        List<Long> found = prices(line); return found.size() == 1 ? found.get(0) : null;
    }

    private static List<Long> prices(String line) {
        List<Long> result = new ArrayList<>(); Matcher matcher = MONEY.matcher(line);
        while (matcher.find()) {
            Long value = amount(matcher.group(1) != null ? matcher.group(1) : matcher.group(2));
            if (value != null) result.add(value);
        }
        return result;
    }

    private static Long amount(String value) {
        try { return new BigDecimal(value).movePointRight(2).longValueExact(); }
        catch (RuntimeException e) { return null; }
    }
    private static int quantity(String value) { Matcher m = QUANTITY.matcher(value); return m.find() ? validQuantity(m.group(1)) : 0; }
    private static int validQuantity(String value) { try { int q = Integer.parseInt(value); return q > 0 && q <= 999 ? q : 0; } catch (RuntimeException e) { return 0; } }
    private static boolean safeName(String value) {
        return value.length() >= 2 && value.length() <= 100 && !FINANCIAL.matcher(value).find()
                && !value.matches("[\\d\\s¥￥:：.,×xX*_-]+") && !value.matches("^(?:数量|单品实付|商品实付|菜品实付|明细实付).*");
    }
    private static String canonical(String text) { return Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\s+", "").toLowerCase(Locale.ROOT); }
    private static long divide(long total, int count) { return BigDecimal.valueOf(total).divide(BigDecimal.valueOf(count), 0, RoundingMode.HALF_UP).longValueExact(); }
    private static <T> List<T> immutable(List<T> source) { return Collections.unmodifiableList(new ArrayList<>(source)); }

    private static final class Parsed {
        String orderId = "", merchant = "", date = "", source = UNKNOWN;
        Long orderPaid, delivery, packing;
        boolean refunded, cancelled, identityUnsafe;
        final Set<String> sourceLabels = new LinkedHashSet<>(), captureIds = new LinkedHashSet<>(), reasons = new LinkedHashSet<>();
        final List<ParsedItem> items = new ArrayList<>();
    }
    private static final class ParsedItem {
        final String name;
        int quantity; Long paid, detailPrice; String basis, reason = "", options = "";
        ParsedItem(String name, int quantity, Long paid, String basis) { this.name = name; this.quantity = quantity; this.paid = paid; this.basis = basis; }
    }
    private static final class Aggregate {
        final String name, merchant, source;
        int quantity; long total, minimum = Long.MAX_VALUE, maximum = Long.MIN_VALUE;
        final Set<Order> orders = new LinkedHashSet<>();
        Aggregate(String name, String merchant, String source) { this.name = name; this.merchant = merchant; this.source = source; }
    }
}
