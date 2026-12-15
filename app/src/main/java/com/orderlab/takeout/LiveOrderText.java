package com.orderlab.takeout;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Whitelists user-selected detail-screen labels. Never returns addresses, phones or raw screen text. */
public final class LiveOrderText {
    private static final String ID_LABELS = "订单编号|订单号码|订单编码|交易订单号|订单号";
    private static final String MERCHANT_LABELS = "商家名称|店铺名称|门店名称|商户名称|商家标题|店铺标题|商家|店铺|门店|商户|品牌";
    private static final String ITEM_LABELS = "商品名称|商品名|菜品名称|餐品名称|菜名|菜品|餐品";
    private static final String PAID_LABELS = "单品实付|菜品实付|餐品实付|明细实付|单项实付|该项实付|行实付";
    private static final Pattern QUANTITY = Pattern.compile("(?:数量\\s*[:：]?\\s*|[×xX*]\\s*)([0-9]{1,4})(?![0-9])");
    private static final Pattern ITEM_PAID = Pattern.compile("(?:" + PAID_LABELS + ")\\s*[:：]?\\s*[¥￥]?\\s*([0-9]{1,7}(?:\\.[0-9]{1,2})?)(?![.0-9])");
    private static final Pattern PACKAGE_OPTIONS = Pattern.compile("^套餐选项\\((.+)\\)\\s*:\\s*(.+)$");
    private static final List<String> LIVE_CHARGE_LABELS = List.of("订单实付|整单实付", "配送费用|配送费|运费", "打包费|包装费|餐盒费");
    private static final Pattern DATE = Pattern.compile("(?<![0-9])(19[0-9]{2}|20[0-9]{2})[-/年](0?[1-9]|1[0-2])[-/月](0?[1-9]|[12][0-9]|3[01])日?(?![0-9])");
    private static final Pattern PHONE = Pattern.compile("(?<![0-9])(?:\\+?86[- ]?)?1[3-9][0-9]{9}(?![0-9])|(?<![0-9])0[0-9]{2,3}[- ]?[0-9]{7,8}(?![0-9])");
    private static final Pattern PRIVATE_ADDR = Pattern.compile("(?:收货地址|详细地址|配送至|送至|联系电话|联系人|隐私号码|联系不上)[^\\n]{0,80}|[^\\n]{0,20}[0-9]+\\s*(?:栋|号楼|单元|室|房)[^\\n]{0,20}");
    private static final Pattern PRIVATE = Pattern.compile("收货|收件|联系人|联系电话|联系方式|手机|电话|配送至|送至|详细地址|隐私号码|虚拟号|先生|女士|(?:(?:省|市|区|县).*(?:路|街|道|巷|小区|号楼|室))|[0-9]+(?:号楼|单元|室|栋)");
    private static final Pattern NON_NAME = Pattern.compile("^(?:订单|交易|下单|支付|实付|实际|合计|总计|小计|配送|运费|包装费|餐盒费|优惠|红包|满减|折扣|退款|退单|状态|日期|时间|收货|来源|平台|商家|店铺|门店|商户|品牌|备注|联系|电话|地址|餐具|数量|单品实付|商品实付|菜品实付|明细实付|商品信息|商品明细|商品合计|商品总额|商品金额|订单详情|全部订单|再来一单|进店|进入店铺|美团外卖|淘宝闪购|饿了么|已送达|已完成|已支付|已取消)");

    private LiveOrderText() { }

    /**
     * Input is labels in their actual screen order; source and a validated list anchor are caller-owned.
     * Metadata alone can be returned: the caller must separately verify it really opened an order detail.
     * Single-item price is emitted only with an explicit paid label bound to the same contiguous item.
     */
    public static String fromDetail(String platform, List<String> lines, String listTime) {
        return parseDetail(platform, flatten(lines), listTime, true, true);
    }

    /** The live screen can contain several distinct “实付” labels. Use positioned rows to resolve their scope. */
    static String fromLiveDetail(String platform, List<String> lines, String listTime, Collection<String> receiptLines) {
        Map<String, Set<String>> dishes = new LinkedHashMap<>(), options = new LinkedHashMap<>();
        List<String> rows = flatten(lines);
        List<String> positionedCharges = new ArrayList<>();
        for (String raw : receiptLines) {
            String line = clean(raw);
            if (line.startsWith("菜名:")) {
                RowItem parsed = item(line.substring(3), true);
                if (parsed != null && parsed.quantity > 0) {
                    String bucket = parsed.name;
                    for (String existing : dishes.keySet()) {
                        if (LivePriceQuoteParser.dishSimilarity(existing, parsed.name) >= 0.78) {
                            bucket = existing;
                            break;
                        }
                    }
                    dishes.computeIfAbsent(bucket, ignored -> new LinkedHashSet<>()).add(line);
                }
                continue;
            }
            Matcher match = PACKAGE_OPTIONS.matcher(line);
            if (match.matches() && safeName(match.group(1)) && safeName(match.group(2))) {
                options.computeIfAbsent(match.group(1), ignored -> new LinkedHashSet<>()).add(match.group(2));
                continue;
            }
            positionedCharges.add(line);
        }
        for (String labels : LIVE_CHARGE_LABELS) {
            if (positionedCharges.stream().noneMatch(row -> row.matches("^(?:" + labels + "):[0-9.]+$"))) continue;
            rows.removeIf(row -> row.matches("^(?:" + labels + ")(?:$|[\\s:¥￥0-9].*)"));
        }
        rows.addAll(positionedCharges);
        StringBuilder result = new StringBuilder(parseDetail(platform, rows, listTime, false, dishes.isEmpty()));
        for (Map.Entry<String, Set<String>> entry : dishes.entrySet()) {
            List<String> preferred = new ArrayList<>();
            for (String line : entry.getValue()) if (ITEM_PAID.matcher(line).find()) preferred.add(line);
            Collection<String> candidates = preferred.isEmpty() ? entry.getValue() : preferred;
            String line = pickUniqueOrConsistentDishRow(candidates);
            if (line.isEmpty()) continue;
            append(result, line.replaceFirst("^菜名:", "菜名：").replace("数量:", "数量：").replace("单品实付:", "单品实付：").replace("明细价:", "明细价："));
            Set<String> choices = options.get(entry.getKey());
            if (choices != null && choices.size() == 1) append(result, "套餐选菜：" + choices.iterator().next());
        }
        return result.toString();
    }

    private static void addMerchantDedup(Set<String> merchants, String candidate) {
        candidate = StoreNavigation.name(candidate);
        if (candidate.isEmpty()) return;
        for (String existing : new ArrayList<>(merchants)) {
            if (LivePriceQuoteParser.merchantSimilarity(existing, candidate) >= 0.78) {
                if (candidate.length() > existing.length() && candidate.contains("店")) {
                    merchants.remove(existing);
                    merchants.add(candidate);
                }
                return;
            }
        }
        merchants.add(candidate);
    }

    /** Collapses OCR spelling variants of the SAME dish across scroll frames if quantity and price agree. */
    private static String pickUniqueOrConsistentDishRow(Collection<String> candidates) {
        if (candidates == null || candidates.isEmpty()) return "";
        if (candidates.size() == 1) return candidates.iterator().next();
        Set<String> priceQtyKeys = new LinkedHashSet<>();
        String best = "";
        for (String line : candidates) {
            int qtyIdx = line.indexOf(" 数量:");
            if (qtyIdx < 0) return "";
            priceQtyKeys.add(line.substring(qtyIdx));
            if (best.isEmpty() || line.length() > best.length()) best = line;
        }
        return priceQtyKeys.size() == 1 ? best : "";
    }

    private static String parseDetail(String platform, List<String> rows, String listTime, boolean allowUnscopedPayment, boolean readItems) {
        Set<String> merchants = new LinkedHashSet<>(), dates = new LinkedHashSet<>();
        Set<String> orderPaid = new LinkedHashSet<>(), delivery = new LinkedHashSet<>(), packing = new LinkedHashSet<>();
        List<RowItem> items = new ArrayList<>();
        RowItem pending = null;
        String state = "";
        for (int i = 0; i < rows.size(); i++) {
            String line = rows.get(i);
            String nextState = state(line);
            if (!nextState.isEmpty()) {
                if (pending != null) { items.add(pending); pending = null; }
                if (statePriority(nextState) >= statePriority(state)) state = nextState;
                continue;
            }
            Value field = read(rows, i, MERCHANT_LABELS, false);
            if (field != null) {
                if (pending != null) { items.add(pending); pending = null; }
                if (safeName(field.value)) addMerchantDedup(merchants, field.value);
                i = field.last; continue;
            }
            field = read(rows, i, "下单时间|订单时间|创建时间|日期", true);
            if (field != null) {
                if (pending != null) { items.add(pending); pending = null; }
                String date = date(field.value); if (!date.isEmpty()) dates.add(date);
                i = field.last; continue;
            }
            Value paid = readMoney(rows, i, allowUnscopedPayment
                    ? "订单实付|整单实付|实付款|实付金额|实际支付|实付" : "订单实付|整单实付");
            Value fee = readMoney(rows, i, "配送费用|配送费|运费");
            Value packingFee = readMoney(rows, i, "打包费|包装费|餐盒费");
            if (paid != null || fee != null || packingFee != null) {
                if (pending != null) { items.add(pending); pending = null; }
                Value selected = paid != null ? paid : fee != null ? fee : packingFee;
                if (!selected.value.isEmpty()) (paid != null ? orderPaid : fee != null ? delivery : packing).add(selected.value);
                i = selected.last; continue;
            }
            if (!readItems) continue;
            field = read(rows, i, ITEM_LABELS, false);
            if (field != null) {
                if (pending != null) items.add(pending);
                pending = item(field.value, true);
                i = field.last; continue;
            }
            Value qty = read(rows, i, "数量", true);
            if (qty != null) {
                if (pending != null) {
                    int number = quantity(qty.value);
                    if (pending.quantity == 0) pending.quantity = number;
                    else if (number != pending.quantity) pending.ambiguous = true;
                }
                i = qty.last; continue;
            }
            if (line.matches("[×xX*]\\s*[0-9]{1,4}")) {
                if (pending != null) {
                    int number = quantity(line);
                    if (pending.quantity == 0) pending.quantity = number;
                    else if (number != pending.quantity) pending.ambiguous = true;
                }
                continue;
            }
            Value itemPaid = readMoney(rows, i, PAID_LABELS);
            if (itemPaid != null) {
                if (pending != null && !itemPaid.value.isEmpty()) {
                    if (pending.paid.isEmpty()) pending.paid = itemPaid.value;
                    else if (!pending.paid.equals(itemPaid.value)) pending.ambiguous = true;
                }
                i = itemPaid.last; continue;
            }
            RowItem inline = item(line, false);
            if (inline != null) {
                if (pending != null) items.add(pending);
                pending = inline; continue;
            }
            // A plain product title is accepted only immediately beside its own explicit quantity.
            if (safeName(line) && i + 1 < rows.size() && rows.get(i + 1).matches("(?:[×xX*]\\s*|数量\\s*[:：]?\\s*)[0-9]{1,4}")) {
                if (pending != null) items.add(pending);
                pending = new RowItem(line); pending.quantity = quantity(rows.get(++i)); continue;
            }
            // Unknown labels, contact sections, totals and interleaved text break item-price association.
            if (pending != null) { items.add(pending); pending = null; }
        }
        if (pending != null) items.add(pending);
        if (dates.isEmpty()) { String fallback = date(clean(listTime)); if (!fallback.isEmpty()) dates.add(fallback); }
        StringBuilder result = new StringBuilder("来源：").append(platform(platform));
        String id = orderId(rows); if (!id.isEmpty()) append(result, "订单号：" + id);
        if (merchants.size() == 1) append(result, "商家：" + merchants.iterator().next());
        if (dates.size() == 1) append(result, "日期：" + dates.iterator().next());
        if (!state.isEmpty()) append(result, "状态：" + state);
        // Repeated identical rows cannot be distinguished from overlapping scroll snapshots.
        Set<String> seen = new LinkedHashSet<>(), repeated = new LinkedHashSet<>();
        for (RowItem entry : items) {
            String key = entry.name + "|" + entry.quantity + "|" + entry.paid;
            if (!seen.add(key)) repeated.add(key);
        }
        for (RowItem entry : items) {
            if (entry.quantity < 1 || !safeName(entry.name)) continue;
            String key = entry.name + "|" + entry.quantity + "|" + entry.paid;
            String row = "菜名：" + entry.name + " 数量：" + entry.quantity;
            if (!entry.paid.isEmpty() && !entry.ambiguous && !repeated.contains(key)) row += " 单品实付：" + entry.paid;
            else row += " 明细价格未显示";
            append(result, row);
        }
        if (orderPaid.size() == 1) append(result, "订单实付：" + orderPaid.iterator().next());
        if (delivery.size() == 1) append(result, "配送费：" + delivery.iterator().next());
        if (packing.size() == 1) append(result, "打包费：" + packing.iterator().next());
        return result.toString();
    }

    /** Masks phone numbers and delivery addresses before persisting screen text locally. */
    public static String sanitizeText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String cleaned = PRIVATE_ADDR.matcher(raw).replaceAll("[已脱敏]");
        cleaned = PHONE.matcher(cleaned).replaceAll("[已脱敏]");
        return cleaned.trim();
    }

    /** Strong labelled order identifier only. Conflicts, phones, tracking IDs and unlabelled digits fail closed. */
    public static String orderId(List<String> lines) {
        List<String> rows = flatten(lines); Set<String> found = new LinkedHashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            Value value = read(rows, i, ID_LABELS, true);
            if (value == null) continue;
            String candidate = value.value.replaceFirst("\\s*复制$", "").replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
            if (strongId(candidate)) found.add(candidate);
        }
        return found.size() == 1 ? found.iterator().next() : "";
    }

    private static boolean strongId(String value) {
        if (PHONE.matcher(value).matches()) return false;
        if (value.matches("[0-9]{10,40}")) return true;
        return value.matches("[A-Z0-9][A-Z0-9_-]{7,63}") && value.matches(".*[A-Z].*") && value.matches(".*[0-9].*");
    }
    private static RowItem item(String value, boolean explicitName) {
        Matcher qty = QUANTITY.matcher(value), paid = ITEM_PAID.matcher(value);
        boolean hasQty = qty.find(), hasPaid = paid.find();
        if (!explicitName && !hasQty) return null;
        int end = value.length();
        if (hasQty) end = Math.min(end, qty.start());
        if (hasPaid) end = Math.min(end, paid.start());
        int currency = value.indexOf('¥'); if (currency >= 0) end = Math.min(end, currency);
        int hidden = value.indexOf("明细价格未显示"); if (hidden >= 0) end = Math.min(end, hidden);
        String name = value.substring(0, end).replaceAll("[\\s:：|]+$", "").trim();
        if (!safeName(name)) return null;
        RowItem result = new RowItem(name);
        if (hasQty) result.quantity = quantity(qty.group(1));
        if (hasPaid) {
            result.paid = amount(paid.group(1));
            if (paid.find()) result.ambiguous = true;
        }
        if (value.matches(".*(?:[-−]\\s*[¥￥]|[¥￥]\\s*[-−]).*")) result.ambiguous = true;
        return result;
    }
    private static Value readMoney(List<String> rows, int i, String labels) {
        Value value = read(rows, i, labels, true);
        if (value == null) return null;
        String raw = value.value;
        if ((raw.equals("¥") || raw.equals("￥")) && value.last + 1 < rows.size()) {
            raw += rows.get(value.last + 1); value = new Value(raw, value.last + 1);
        }
        String confirmed = amount(raw);
        return new Value(confirmed, confirmed.isEmpty() ? i : value.last);
    }
    private static Value read(List<String> rows, int index, String labels, boolean compact) {
        Matcher matcher = Pattern.compile("^(?:" + labels + ")(.*)$").matcher(rows.get(index));
        if (!matcher.matches()) return null;
        String tail = matcher.group(1);
        if (tail.isEmpty() || tail.matches("\\s*[:：]\\s*")) {
            return index + 1 < rows.size() ? new Value(rows.get(index + 1), index + 1) : new Value("", index);
        }
        if (tail.startsWith(":") || tail.startsWith("：") || Character.isWhitespace(tail.charAt(0)))
            return new Value(tail.replaceFirst("^[\\s:：]+", "").trim(), index);
        if (compact && tail.matches("[¥￥0-9].*")) return new Value(tail.trim(), index);
        return null;
    }
    private static String amount(String raw) {
        String value = raw.replaceAll("\\s+", "");
        if (!value.matches("[¥￥]?[0-9]{1,7}(?:\\.[0-9]{1,2})?元?")) return "";
        try { return new BigDecimal(value.replaceAll("[¥￥元]", "")).setScale(2).toPlainString(); }
        catch (RuntimeException ignored) { return ""; }
    }
    private static int quantity(String raw) {
        String value = raw.replaceFirst("^(?:数量\\s*[:：]?\\s*|[×xX*]\\s*)", "").trim();
        if (!value.matches("[0-9]{1,3}")) return 0;
        int number = Integer.parseInt(value); return number >= 1 && number <= 999 ? number : 0;
    }
    private static String date(String raw) {
        Matcher matcher = DATE.matcher(raw); Set<String> values = new LinkedHashSet<>();
        while (matcher.find()) try {
            values.add(LocalDate.of(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3))).toString());
        } catch (RuntimeException ignored) { }
        return values.size() == 1 ? values.iterator().next() : "";
    }
    private static boolean safeName(String value) {
        return value.length() >= 2 && value.length() <= 100 && !NON_NAME.matcher(value).find()
                && !PRIVATE.matcher(value).find() && !PHONE.matcher(value).find()
                && !value.matches("[0-9\\s¥￥:：.,×xX*_-]+") && value.indexOf('¥') < 0;
    }
    private static String state(String raw) {
        String value = raw.replaceFirst("^(?:订单状态|交易状态|状态)\\s*[:：]?\\s*", "").trim();
        if (value.matches("(?:已退款|退款成功|部分退款|退款中|退款申请中|退款审核中|退款处理中|退单成功|退款完成)(?:\\s.*)?")
                || raw.matches("退款金额(?:\\s*[:：].*)?")) return "退款相关，需复核";
        if (value.matches("已取消|订单已取消|交易关闭|已关闭|支付超时")) return "已取消";
        if (value.matches("待付款|待支付")) return "待付款";
        if (value.matches("已送达|订单已完成|已完成|交易成功|已支付|支付成功|已收货|配送中|商家已接单|备餐中")) return value;
        return "";
    }
    private static int statePriority(String state) {
        return state.contains("退款") ? 3 : state.equals("已取消") || state.equals("待付款") ? 2 : state.isEmpty() ? 0 : 1;
    }
    private static String platform(String raw) {
        String value = clean(raw).toLowerCase(Locale.ROOT);
        if (value.contains("美团") || value.contains("meituan")) return "美团";
        if (value.contains("淘宝") || value.contains("taobao")) return "淘宝闪购";
        if (value.contains("饿了么") || value.contains("eleme") || value.contains("me.ele")) return "饿了么";
        return "未知来源";
    }
    private static List<String> flatten(List<String> lines) {
        if (lines == null) return Collections.emptyList();
        List<String> result = new ArrayList<>();
        for (String entry : lines) for (String raw : clean(entry).split("[\\r\\n]+")) {
            String value = raw.trim(); if (!value.isEmpty()) result.add(value);
        }
        return result;
    }
    private static String clean(String value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("[\\u200B-\\u200D\\uFEFF]", "").trim();
    }
    private static void append(StringBuilder result, String line) { result.append('\n').append(line); }
    private static final class Value {
        final String value; final int last;
        Value(String value, int last) { this.value = value; this.last = last; }
    }
    private static final class RowItem {
        final String name; int quantity; String paid = ""; boolean ambiguous;
        RowItem(String name) { this.name = name; }
    }
}
