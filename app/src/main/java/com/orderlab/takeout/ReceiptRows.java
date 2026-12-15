package com.orderlab.takeout;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Conservative geometry rules for ONE visible receipt snapshot. No device or Android dependency. */
final class ReceiptRows {
    static final class Label {
        final String text;
        final int left, top, right, bottom;
        Label(String text, int left, int top, int right, int bottom) {
            this.text = text; this.left = left; this.top = top; this.right = right; this.bottom = bottom;
        }
    }

    static final class DishRegion {
        final String name;
        final int left, top, right, bottom;
        DishRegion(String name, int left, int top, int right, int bottom) {
            this.name = name; this.left = left; this.top = top; this.right = right; this.bottom = bottom;
        }
    }

    private static final String NUMBER = "([0-9]{1,7}(?:\\.[0-9]{1,2})?)(?![.0-9])";
    private static final Pattern MONEY = Pattern.compile("^[¥￥]\\s*" + NUMBER + "$");
    private static final Pattern PAID = Pattern.compile("^(?:单品实付|实付)\\s*[:：]?\\s*[¥￥]?\\s*" + NUMBER + "$");
    // OCR may merge the confirmed price and the unsigned crossed-out price into one right-column line.
    // Only the explicitly scoped first amount is usable; the second amount never becomes another Price.
    private static final Pattern MERGED_PAID = Pattern.compile("^(?:单品实付|实付)\\s*[:：]?\\s*[¥￥]?\\s*" + NUMBER
            + "\\s*(?:(?:原价|划线价)\\s*[:：]?\\s*)?[¥￥]\\s*" + NUMBER + "$");
    private static final Pattern QUANTITY = Pattern.compile("^(?:[×xX*]\\s*|数量\\s*[:：]?\\s*)([0-9]{1,3})$");
    private static final Pattern FEE = Pattern.compile("^(配送费用|配送费|运费|打包费|包装费|餐盒费)(.*)$");
    private static final Pattern TOTAL = Pattern.compile("^(?:价格明细|费用明细|订单实付|整单实付|实付款|实付合计|合计|总计|实际支付)(.*)$");
    private static final Pattern PRIVATE = Pattern.compile("1[3-9][0-9]{9}|联系电话|收货|收件|联系人|隐私号码|虚拟号|先生|女士|地址|[0-9]+(?:室|单元|号楼|栋)");
    private static final Pattern NON_PRODUCT = Pattern.compile("^(?:订单|交易|下单|支付|实付|合计|总计|配送|运费|打包费|包装费|餐盒费|优惠|红包|满减|折扣|退款|状态|日期|来源|平台|商家|店铺|门店|商户|品牌|备注|联系|电话|餐具|数量|价格明细|费用明细|商品信息|商品总额|商品金额|全部订单|再来一单|进店|进入|美团|淘宝|饿了么|已送达|已完成|推荐|猜你喜欢|广告|好评|去评价|查看更多|本店热销|热销推荐)");
    private static final Pattern OPTION = Pattern.compile("^(?:[0-9]{1,2}[/、]|(?:规格|口味|做法|辣度|选项|已选|套餐选项)[:：]|【(?:烧烤|口味|做法|辣度|规格|盒饭)】(?:不辣|微辣|中辣|重辣|少辣|我要分装)|(?:大份|小份|中份|常规|标准|单人份|双人份|[1-9]人份|不辣|微辣|中辣|重辣|特辣|咸甜|甘梅|椒盐|孜然|香辣|麻辣|微糖|少糖|半糖|无糖|正常糖|去冰|少冰|常温|热|冰)(?:[,，、/\\s]+(?:大份|小份|中份|常规|标准|单人份|双人份|[1-9]人份|不辣|微辣|中辣|重辣|特辣|咸甜|甘梅|椒盐|孜然|香辣|麻辣|微糖|少糖|半糖|无糖|正常糖|去冰|少冰|常温|热|冰|实付不满.*))*$|特辣[（(]实付不满.*|【盒饭】我要分装.*|我要分装.*|餐具.*|无需餐具.*)");
    private static final Pattern ORDER_TIME_ROW = Pattern.compile("^(?:下单时间|订单时间|创建时间|支付时间|送达时间)(.*)$");
    private static final Pattern ORDER_ID_ROW = Pattern.compile("^(?:订单编号|订单号码|订单编码|交易订单号|订单号)(.*)$");
    private static final Pattern DATE_VALUE = Pattern.compile("(?<![0-9])(19[0-9]{2}|20[0-9]{2})[-/年](0?[1-9]|1[0-2])[-/月](0?[1-9]|[12][0-9]|3[01])日?(?![0-9])");
    private static final Pattern PHONE_STRICT = Pattern.compile("(?<![0-9])(?:\\+?86[- ]?)?1[3-9][0-9]{9}(?![0-9])|(?<![0-9])0[0-9]{2,3}[- ]?[0-9]{7,8}(?![0-9])");
    private static final Pattern MERCHANT_HEADER_SUFFIX = Pattern.compile("(?:[>›❯＞]|店[)）]?|饭馆|饭店|餐厅|小馆|小厨|厨房|面馆|粉馆|饺子|烧烤|炸鸡|汉堡|披萨|麻辣烫|火锅|烤肉|盖饭|便当|快餐|粥铺|茶饮|奶茶|咖啡|食堂|大排档|海鲜|喜茶|奈雪|霸王茶姬|瑞幸|库迪|麦当劳|肯德基|必胜客|坊|居|斋|楼|轩|堂|馆|记|屋|铺)[)）]?$");
    private static final Pattern NON_MERCHANT = Pattern.compile("^(?:订单|交易|下单|支付|实付|合计|总计|配送|运费|打包|包装|餐盒|优惠|红包|满减|折扣|退款|状态|日期|时间|来源|平台|备注|联系|电话|地址|餐具|数量|价格明细|费用明细|商品|全部订单|我的订单|再来一单|再买一单|申请售后|致电商家|拨打电话|客服|评价|去评价|进店|进入店铺|已送达|已完成|已取消|待付款|待评价|送至|收货|骑手|骑士|商家自配|平台专送|准时宝|食无忧|外卖到家|到店自取|外卖配送|立即送出|预约配送|1对1急送|超20分钟免单|适量点餐|温馨提示|闪购准时达|美团快送)");

    private ReceiptRows() { }

    static List<String> enrich(List<Label> input, int viewportWidth) {
        if (input == null || viewportWidth <= 0) return Collections.emptyList();
        List<Label> labels = new ArrayList<>(); Set<String> seen = new LinkedHashSet<>();
        for (Label raw : input) {
            if (raw == null || raw.text == null || raw.left < 0 || raw.top < 0 || raw.right <= raw.left || raw.bottom <= raw.top || raw.right > viewportWidth) continue;
            String text = clean(raw.text);
            if (text.isEmpty() || text.length() > 240 || PRIVATE.matcher(text).find()) continue;
            String key = text + "|" + raw.left + "|" + raw.top + "|" + raw.right + "|" + raw.bottom;
            if (seen.add(key)) labels.add(new Label(text, raw.left, raw.top, raw.right, raw.bottom));
        }
        labels.sort(Comparator.comparingInt((Label l) -> l.top).thenComparingInt(l -> l.left));
        labels = mergePackageContinuation(labels, viewportWidth);
        // Split glyphs must be horizontal neighbours with a common baseline, never merely adjacent in traversal order.
        List<Label> joined = new ArrayList<>(labels);
        for (Label symbol : labels) if (symbol.text.matches("[¥￥×xX*]")) {
            List<Label> values = new ArrayList<>();
            for (Label number : labels) if (number.left >= symbol.right && number.left - symbol.right <= viewportWidth * .055
                    && sameRow(symbol, number) && number.text.matches("[0-9]{1,7}(?:\\.[0-9]{1,2})?")) values.add(number);
            if (values.size() == 1) joined.add(union(symbol.text + values.get(0).text, symbol, values.get(0)));
        }
        List<Price> prices = new ArrayList<>(); List<Label> quantities = new ArrayList<>();
        for (Label label : joined) {
            Matcher paid = PAID.matcher(label.text), merged = MERGED_PAID.matcher(label.text), money = MONEY.matcher(label.text), count = QUANTITY.matcher(label.text);
            if (paid.matches()) addPrice(prices, new Price(label, amount(paid.group(1)), true));
            else if (label.left >= viewportWidth * .60 && merged.matches()) addPrice(prices, new Price(label, amount(merged.group(1)), true));
            else if (money.matches()) addPrice(prices, new Price(label, amount(money.group(1)), false));
            if (count.matches() && Integer.parseInt(count.group(1)) > 0) quantities.add(label);
        }
        for (Label marker : labels) if (marker.text.matches("实付|单品实付")) {
            List<Price> nearby = new ArrayList<>();
            for (Price price : prices) if (!price.paid && price.box.left >= marker.right && price.box.left - marker.right <= viewportWidth * .16 && sameRow(marker, price.box)) nearby.add(price);
            if (nearby.size() == 1) addPrice(prices, new Price(union("", marker, nearby.get(0).box), nearby.get(0).value, true));
        }
        List<Label> financial = new ArrayList<>(); List<String> result = new ArrayList<>();
        Set<Price> moneyAssignedToFinance = new LinkedHashSet<>();
        for (Label marker : labels) {
            Matcher fee = FEE.matcher(marker.text), total = TOTAL.matcher(marker.text);
            boolean isFee = fee.matches(), isTotal = total.matches();
            if (!isFee && !isTotal) continue;
            financial.add(marker);
            String key = isFee ? fee.group(1).replace("配送费用", "配送费") : "订单实付";
            String inline = financialAmount(marker.text, isFee ? fee.group(1) : "");
            List<Price> rowPrices = new ArrayList<>();
            for (Price price : prices) if (price.box.left >= marker.right - viewportWidth * .025
                    && (sameRow(marker, price.box) || isFee && price.box.left >= viewportWidth * .60
                        && sameFeeRow(marker, price.box))) rowPrices.add(price);
            Price selected = choose(rowPrices);
            if (!inline.isEmpty()) result.add(key + "：" + inline);
            else if (selected != null) result.add(key + "：" + selected.value);
            moneyAssignedToFinance.addAll(rowPrices);
        }
        List<Anchor> anchors = new ArrayList<>();
        for (Label title : labels) {
            if (!product(title, viewportWidth)) continue;
            List<Price> aligned = new ArrayList<>();
            for (Price price : prices) if (!moneyAssignedToFinance.contains(price) && price.box.left >= viewportWidth * .60
                    && price.box.left >= title.right - viewportWidth * .03 && sameRow(title, price.box)) aligned.add(price);
            if (aligned.isEmpty()) continue;
            Price selected = choose(aligned);
            if (selected != null) anchors.add(new Anchor(title, selected));
        }
        anchors.sort(Comparator.comparingInt(a -> a.title.top));
        for (Anchor anchor : anchors) {
            // Two competing titles on the same baseline are not resolved by visual proximity alone.
            boolean competing = false;
            for (Anchor other : anchors) if (other != anchor && sameRow(anchor.title, other.title)) competing = true;
            if (competing) continue;
            int end = anchor.title.top + (int) Math.round(viewportWidth * .40);
            for (Anchor other : anchors) if (other.title.top > anchor.title.top) end = Math.min(end, other.title.top);
            for (Label marker : financial) if (marker.top > anchor.title.top) end = Math.min(end, marker.top);
            List<Label> counts = new ArrayList<>();
            for (Label count : quantities) if (count.top >= anchor.title.top - Math.max(2, height(anchor.title) / 3)
                    && count.bottom <= end && count.left >= anchor.title.left - viewportWidth * .06
                    && count.left <= viewportWidth * .70) {
                boolean duplicate = false;
                for (Label prior : counts) if (sameRow(prior, count) && prior.text.equals(count.text)) duplicate = true;
                if (!duplicate) counts.add(count);
            }
            if (counts.size() != 1) continue;
            Matcher qty = QUANTITY.matcher(counts.get(0).text); if (!qty.matches()) continue;
            String name = cleanDishTitle(anchor.title.text);
            if (name.length() < 2) continue;
            String row = "菜名：" + name + " 数量：" + qty.group(1)
                    + (anchor.price.paid ? " 单品实付：" : " 明细价：") + anchor.price.value;
            result.add(row);
            if (name.matches(".*(?:套餐|随心选|组合|拼盘|两荤|两素).*")) {
                Set<String> choices = new LinkedHashSet<>();
                for (Label option : labels) if (option.top >= anchor.title.bottom - height(anchor.title) / 3
                        && option.bottom <= Math.min(end, counts.get(0).bottom) && option.left >= anchor.title.left - viewportWidth * .04
                        && option.right < viewportWidth * .78 && optionText(option.text)) choices.add(option.text);
                if (!choices.isEmpty()) result.add("套餐选项（" + name + "）：" + String.join(" / ", choices));
            }
        }
        extractPositionedMetadata(labels, anchors, viewportWidth, result);
        return Collections.unmodifiableList(new ArrayList<>(new LinkedHashSet<>(result)));
    }

    /**
     * Locates dish thumbnail crop regions directly to the left of detected dish titles.
     * Pure geometry so callers can crop thumbnails from live or imported bitmaps safely.
     */
    static List<DishRegion> locateDishThumbnails(List<Label> input, int viewportWidth, int viewportHeight) {
        if (input == null || viewportWidth <= 0 || viewportHeight <= 0) return Collections.emptyList();
        List<Label> labels = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Label raw : input) {
            if (raw == null || raw.text == null || raw.left < 0 || raw.top < 0 || raw.right <= raw.left
                    || raw.bottom <= raw.top || raw.right > viewportWidth || raw.bottom > viewportHeight) continue;
            String text = clean(raw.text);
            if (text.isEmpty() || text.length() > 240 || PRIVATE.matcher(text).find()) continue;
            String key = text + "|" + raw.left + "|" + raw.top + "|" + raw.right + "|" + raw.bottom;
            if (seen.add(key)) labels.add(new Label(text, raw.left, raw.top, raw.right, raw.bottom));
        }
        labels.sort(Comparator.comparingInt((Label l) -> l.top).thenComparingInt(l -> l.left));
        labels = mergePackageContinuation(labels, viewportWidth);
        List<DishRegion> regions = new ArrayList<>();
        Set<String> seenDishes = new LinkedHashSet<>();
        for (Label title : labels) {
            if (!isThumbDishCandidate(title, viewportWidth)) continue;
            if (!cleanMerchantCandidate(title.text).isEmpty()) continue;
            if (title.left < viewportWidth * .12 || title.left > viewportWidth * .48) continue;
            boolean hasPriceOrQty = false;
            for (Label peer : labels) {
                if (peer == title) continue;
                if (peer.left >= viewportWidth * .55 && (sameRow(title, peer) || Math.abs(peer.top - title.top) <= viewportWidth * .06)
                        && (peer.text.matches(".*(?:[¥￥yY]\\s*[0-9]|[0-9]+\\s*元|实付|优惠后|到手价).*")
                            || peer.text.matches("[¥￥]")
                            || peer.text.matches("[0-9]{1,5}(?:\\.[0-9]{1,2})?"))) {
                    hasPriceOrQty = true;
                    break;
                }
                if (peer.top >= title.bottom - 8 && peer.top <= title.bottom + viewportWidth * .24
                        && Math.abs(peer.left - title.left) <= viewportWidth * .14
                        && QUANTITY.matcher(peer.text).matches()) {
                    hasPriceOrQty = true;
                    break;
                }
            }
            if (!hasPriceOrQty) continue;
            int thumbRight = title.left - Math.max(4, (int) Math.round(viewportWidth * .014));
            int minLeft = Math.max(0, (int) Math.round(viewportWidth * .028));
            int availW = thumbRight - minLeft;
            int minSide = Math.max(36, (int) Math.round(viewportWidth * .09));
            int maxSide = Math.max(minSide, (int) Math.round(viewportWidth * .24));
            if (availW < minSide) continue;
            int side = Math.min(availW, maxSide);
            int left = Math.max(0, thumbRight - side);
            int top = Math.max(0, title.top - Math.max(2, (int) Math.round(side * .04)));
            int bottom = Math.min(viewportHeight, top + side);
            if (bottom - top < minSide) {
                top = Math.max(0, bottom - side);
            }
            if (bottom - top < minSide || thumbRight - left < minSide) continue;
            String cleanName = cleanDishTitle(title.text);
            if (cleanName.length() >= 2 && seenDishes.add(cleanName)) {
                regions.add(new DishRegion(cleanName, left, top, thumbRight, bottom));
            }
        }
        return Collections.unmodifiableList(regions);
    }

    /**
     * Allows locating the first dish thumbnail even if a dish name doesn't contain a hardcoded food noun
     * (e.g. 招牌双拼 / 经典组合), while strictly rejecting packaging, specs, headers, and non-product text.
     */
    private static boolean isThumbDishCandidate(Label label, int width) {
        if (product(label, width)) return true;
        String text = label.text;
        if (label.left > width * .55 || label.right > width * .87 || height(label) > width * .16) return false;
        if (text.length() < 2 || text.length() > 60 || NON_PRODUCT.matcher(text).find()
                || NON_MERCHANT.matcher(text).find() || OPTION.matcher(text).find()) return false;
        if (text.matches(".*[¥￥×].*") || text.matches("[0-9\\s:：.,xX*_-]+") || text.contains("/")
                || text.matches("^共\\s*[0-9]+\\s*件.*") || text.endsWith("店") || text.endsWith("店)")) return false;
        return !text.contains("我要分装") && !text.contains("实付不满") && !text.contains("餐具")
                && !text.contains("打包盒") && !text.contains("月售") && !text.contains("好评");
    }

    /** Extracts store name, primary dish name, and dish thumbnail from a live checkout screenshot (e.g. 淘宝闪购/美团结算页). */
    static final class CheckoutSnapshot {
        final String merchant;
        final String dishName;
        CheckoutSnapshot(String merchant, String dishName) {
            this.merchant = merchant == null ? "" : merchant;
            this.dishName = dishName == null ? "" : dishName;
        }
    }

    // Both snapshots must come from one checkout window. Never splice conflicting shops or dishes.
    static CheckoutSnapshot checkoutFromSources(List<Label> ocr, int ocrWidth, List<Label> nodes, int nodeWidth) {
        CheckoutSnapshot a = extractCheckoutHeaderAndDish(ocr, ocrWidth);
        CheckoutSnapshot b = extractCheckoutHeaderAndDish(nodes, nodeWidth);
        if (!a.merchant.isEmpty() && !b.merchant.isEmpty() && !StoreNavigation.matches(a.merchant, b.merchant)) return null;
        if (!a.dishName.isEmpty() && !b.dishName.isEmpty()
                && LivePriceQuoteParser.dishSimilarity(a.dishName, b.dishName) < .70) return null;
        String merchant = a.merchant.isEmpty() || !StoreNavigation.branch(b.merchant).isEmpty() ? b.merchant : a.merchant;
        return new CheckoutSnapshot(merchant, b.dishName.isEmpty() ? a.dishName : b.dishName);
    }

    static CheckoutSnapshot extractCheckoutHeaderAndDish(List<Label> input, int viewportWidth) {
        if (input == null || input.isEmpty() || viewportWidth <= 0) return new CheckoutSnapshot("", "");
        List<Label> labels = new ArrayList<>();
        for (Label raw : input) {
            if (raw == null || raw.text == null || raw.left < 0 || raw.top < 0
                    || raw.right <= raw.left || raw.bottom <= raw.top || raw.right > viewportWidth) continue;
            String text = clean(raw.text);
            if (!text.isEmpty() && text.length() <= 160 && !PRIVATE.matcher(text).find()) {
                labels.add(new Label(text, raw.left, raw.top, raw.right, raw.bottom));
            }
        }
        labels.sort(Comparator.comparingInt((Label l) -> l.top).thenComparingInt(l -> l.left));
        labels = mergePackageContinuation(labels, viewportWidth);

        Label dishLabel = null;
        for (Label candidate : labels) {
            if (!product(candidate, viewportWidth) || !cleanMerchantCandidate(candidate.text).isEmpty()) continue;
            if (candidate.left < viewportWidth * .12 || candidate.left > viewportWidth * .48) continue;
            boolean hasPriceOrQty = false;
            for (Label peer : labels) {
                if (peer == candidate) continue;
                if (peer.left >= viewportWidth * .55 && (sameRow(candidate, peer) || Math.abs(peer.top - candidate.top) <= viewportWidth * .06)
                        && peer.text.matches(".*(?:[¥￥]\\s*[0-9]|[0-9]+\\s*元|实付|优惠后|到手价).*")) {
                    hasPriceOrQty = true;
                    break;
                }
                if (peer.top >= candidate.bottom - 8 && peer.top <= candidate.bottom + viewportWidth * .24
                        && Math.abs(peer.left - candidate.left) <= viewportWidth * .14
                        && QUANTITY.matcher(peer.text).matches()) {
                    hasPriceOrQty = true;
                    break;
                }
            }
            if (hasPriceOrQty) {
                dishLabel = candidate;
                break;
            }
        }
        String dishName = dishLabel == null ? "" : cleanDishTitle(dishLabel.text);
        String merchant = "";
        int searchBottom = dishLabel != null ? dishLabel.top : Integer.MAX_VALUE;
        int searchTop = dishLabel != null ? Math.max(0, dishLabel.top - (int) (viewportWidth * .65)) : 0;
        int best = -1;
        for (Label candidate : labels) {
            if (candidate.bottom > searchBottom || candidate.top < searchTop) continue;
            if (candidate.left > viewportWidth * .45) continue;
            String m = headerName(candidate, labels, viewportWidth);
            if (m.isEmpty()) continue;
            int score = StoreNavigation.branch(m).isEmpty() ? 0 : 4;
            if (candidate.text.matches("^(淘宝闪购|闪购|美团外卖|购).*")) score += 2;
            if (score >= best) {
                best = score;
                merchant = m;
            }
        }
        return new CheckoutSnapshot(merchant, dishName);
    }

    private static void extractPositionedMetadata(List<Label> labels, List<Anchor> anchors, int viewportWidth, List<String> result) {
        Set<String> dates = new LinkedHashSet<>();
        Set<String> ids = new LinkedHashSet<>();
        for (Label marker : labels) {
            Matcher time = ORDER_TIME_ROW.matcher(marker.text);
            if (time.matches()) {
                String inlineDate = extractDate(time.group(1));
                if (!inlineDate.isEmpty()) dates.add(inlineDate);
                else {
                    for (Label peer : labels) {
                        if (peer == marker || peer.left < marker.right - viewportWidth * .04) continue;
                        if (!sameRow(marker, peer) && !sameFeeRow(marker, peer)) continue;
                        String found = extractDate(peer.text);
                        if (!found.isEmpty()) dates.add(found);
                    }
                }
            }
            Matcher idMatch = ORDER_ID_ROW.matcher(marker.text);
            if (idMatch.matches()) {
                String inlineId = extractStrongId(idMatch.group(1));
                if (!inlineId.isEmpty()) ids.add(inlineId);
                else {
                    for (Label peer : labels) {
                        if (peer == marker || peer.left < marker.right - viewportWidth * .04) continue;
                        if (!sameRow(marker, peer) && !sameFeeRow(marker, peer)) continue;
                        String found = extractStrongId(peer.text);
                        if (!found.isEmpty()) ids.add(found);
                    }
                }
            }
        }
        if (dates.size() == 1) result.add("下单时间：" + dates.iterator().next());
        if (ids.size() == 1) result.add("订单编号：" + ids.iterator().next());
        if (!anchors.isEmpty()) {
            int firstDishTop = anchors.get(0).title.top;
            Set<String> merchants = new LinkedHashSet<>();
            for (Label label : labels) {
                if (label.bottom > firstDishTop || label.top < firstDishTop - viewportWidth * .65) continue;
                if (label.left > viewportWidth * .45 || label.right > viewportWidth * .94) continue;
                String candidate = headerName(label, labels, viewportWidth);
                if (!candidate.isEmpty()) merchants.add(candidate);
            }
            if (merchants.size() == 1) result.add("商家名称：" + merchants.iterator().next());
        }
    }

    private static String extractDate(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        Matcher matcher = DATE_VALUE.matcher(raw);
        Set<String> found = new LinkedHashSet<>();
        while (matcher.find()) {
            try {
                found.add(LocalDate.of(Integer.parseInt(matcher.group(1)),
                        Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3))).toString());
            } catch (RuntimeException ignored) { }
        }
        return found.size() == 1 ? found.iterator().next() : "";
    }

    private static String extractStrongId(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String value = raw.replaceFirst("^[\\s:：]+", "").replaceFirst("\\s*复制$", "")
                .replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (PHONE_STRICT.matcher(value).matches()) return "";
        if (value.matches("[0-9]{10,40}")) return value;
        if (value.matches("[A-Z0-9][A-Z0-9_-]{7,63}") && value.matches(".*[A-Z].*") && value.matches(".*[0-9].*")) return value;
        return "";
    }

    private static String headerName(Label label, List<Label> labels, int width) {
        String text = label.text;
        // A platform badge and the name can be separate OCR boxes on the same row.
        boolean badge = text.matches("^(?:淘宝闪购|闪购|美团外卖|美团|购).+");
        for (Label peer : labels) {
            if (peer == label || !sameRow(label, peer)) continue;
            if (peer.right <= label.left && label.left - peer.right < width * .09
                    && peer.text.matches("淘宝闪购|闪购|美团外卖|美团|购")) badge = true;
            if (peer.left >= label.right && peer.left - label.right < width * .09
                    && peer.text.matches("[（(][^()（）]{1,22}店[)）]")) text += peer.text;
        }
        return cleanMerchantCandidate(text + (badge ? "›" : ""));
    }

    private static String cleanMerchantCandidate(String raw) {
        boolean arrow = clean(raw).matches(".*[>›❯＞→»]$");
        String text = StoreNavigation.name(clean(raw));
        if (text.length() < 2 || text.length() > 42) return "";
        if (PRIVATE.matcher(text).find() || NON_MERCHANT.matcher(text).find() || OPTION.matcher(text).find()) return "";
        if (text.matches(".*[¥￥×].*") || text.matches("[0-9\\s:：.,xX*_-]+")) return "";
        if (!arrow && !MERCHANT_HEADER_SUFFIX.matcher(text).find()) return "";
        String stripped = text.replaceAll("[\\s>›❯＞]+$", "").trim();
        if (stripped.length() < 2 || stripped.length() > 40 || NON_MERCHANT.matcher(stripped).find()) return "";
        return stripped;
    }

    private static String cleanDishTitle(String raw) {
        if (raw == null) return "";
        return clean(raw)
                .replaceFirst("^[|｜丨!！·•]+\\s*", "")
                .replaceAll("[\\s]*[vV↘↗⌄∨>›❯]+$", "")
                .replaceAll("\\([^\\)]{0,24}$", "")
                .trim();
    }

    static boolean hasMultiplePricedItems(List<Label> rows, int width) {
        int first = -1;
        for (Label row : rows) {
            if (row.left < width * .12 || row.left > width * .48 || !product(row, width)) continue;
            for (Label price : rows) {
                if (price.left < width * .55 || !sameRow(row, price)
                        || !price.text.matches("^[¥￥]\\s*[1-9]\\d*(?:\\.\\d{1,2})?$")) continue;
                if (first >= 0 && Math.abs(first - row.top) > width * .10) return true;
                first = row.top;
            }
        }
        return false;
    }

    private static boolean product(Label label, int width) {
        String text = label.text;
        if (label.left > width * .60 || label.right > width * .87 || label.right - label.left > width * .68 || height(label) > width * .18) return false;
        if (text.length() < 2 || text.length() > 100 || NON_PRODUCT.matcher(text).find() || OPTION.matcher(text).find()) return false;
        if (text.matches(".*[¥￥×].*") || text.matches("[0-9\\s:：.,xX*_-]+") || text.contains("/") || text.endsWith("店") || text.endsWith("店)")) return false;
        return text.startsWith("【") || text.matches(".*(?:饭|面|粉|套餐|饼|肠|卷|串|粥|汤|豆|菜|米|肉|鸡|鸭|鱼|虾|牛|猪|蛋|奶|茶|咖啡|可乐|饮料|果|薯|汉堡|披萨|沙拉|拿铁|芝士|烧烤|螺|蟹|贝|蚝|蛙|煲|锅|烤|炸|炒|卤|蒸|焖|甜|糕|酥|包|饺|翅|排|腿|丸|乳|芋|芒|椰|冰|沙|饮).*");
    }
    private static List<Label> mergePackageContinuation(List<Label> input, int width) {
        Set<Label> consumed = new LinkedHashSet<>();
        List<Label> result = new ArrayList<>();
        for (Label title : input) {
            if (consumed.contains(title)) continue;
            if (!title.text.startsWith("【") || !title.text.matches(".*(?:套餐|随心选|组合|两荤|两素).*\\+$") || !product(title, width)) {
                result.add(title); continue;
            }
            List<Label> candidates = new ArrayList<>();
            for (Label next : input) {
                if (next == title || consumed.contains(next) || next.text.length() > 12 || !product(next, width)) continue;
                int gap = next.top - title.bottom;
                if (Math.abs(next.left - title.left) > Math.max(4, width * .02)
                        || gap < -Math.min(height(title), height(next)) * .25
                        || gap > Math.max(height(title), height(next)) * .65
                        || next.top <= title.top || height(next) > height(title) * 1.7) continue;
                boolean independentlyPaid = false;
                for (Label peer : input) if (peer.left >= width * .60 && sameRow(next, peer)
                        && (PAID.matcher(peer.text).matches() || MERGED_PAID.matcher(peer.text).matches() || peer.text.matches("实付|单品实付"))) independentlyPaid = true;
                if (!independentlyPaid) candidates.add(next);
            }
            if (candidates.size() == 1) {
                Label continuation = candidates.get(0);
                consumed.add(continuation);
                result.add(union(title.text + continuation.text, title, continuation));
            } else result.add(title);
        }
        result.sort(Comparator.comparingInt((Label l) -> l.top).thenComparingInt(l -> l.left));
        return result;
    }
    private static boolean optionText(String text) {
        return text.length() <= 120 && !text.matches(".*[¥￥×].*") && !NON_PRODUCT.matcher(text).find()
                && (OPTION.matcher(text).find() || text.contains("/"));
    }
    private static String financialAmount(String text, String fee) {
        Matcher paid = Pattern.compile("(?:实付|实付款|订单实付|整单实付|实际支付)\\s*[:：]?\\s*[¥￥]?\\s*" + NUMBER).matcher(text);
        if (paid.find()) { String value = amount(paid.group(1)); return paid.find() ? "" : value; }
        if (!fee.isEmpty()) {
            Matcher plain = Pattern.compile("^" + Pattern.quote(fee)
                    + "\\s*(?:\\(?[?iℹ]\\)?)?\\s*[:：]?\\s*[¥￥]\\s*" + NUMBER + "$").matcher(text);
            if (plain.matches()) return amount(plain.group(1));
        }
        return "";
    }
    private static Price choose(List<Price> values) {
        List<Price> confirmed = new ArrayList<>();
        for (Price value : values) if (value.paid) confirmed.add(value);
        List<Price> candidates = confirmed.isEmpty() ? values : confirmed;
        Price result = null;
        for (Price candidate : candidates) {
            if (result == null) result = candidate;
            else if (!candidate.value.equals(result.value) || !sameRow(candidate.box, result.box)) return null;
        }
        return result;
    }
    private static void addPrice(List<Price> prices, Price next) {
        for (Price old : prices) if (old.paid == next.paid && old.value.equals(next.value) && sameRow(old.box, next.box)
                && Math.abs(old.box.right - next.box.right) <= Math.max(3, height(next.box))) return;
        prices.add(next);
    }
    private static boolean sameRow(Label a, Label b) {
        int overlap = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
        int small = Math.min(height(a), height(b));
        return overlap >= small * .55 && Math.abs(a.top - b.top) <= Math.max(3, small * .70);
    }
    private static boolean sameFeeRow(Label marker, Label price) {
        int shorter = Math.min(height(marker), height(price));
        int overlap = Math.min(marker.bottom, price.bottom) - Math.max(marker.top, price.top);
        return overlap >= shorter * .75 && Math.abs(marker.top + marker.bottom - price.top - price.bottom) <= shorter;
    }
    private static int height(Label label) { return label.bottom - label.top; }
    private static Label union(String text, Label a, Label b) {
        return new Label(text, Math.min(a.left, b.left), Math.min(a.top, b.top), Math.max(a.right, b.right), Math.max(a.bottom, b.bottom));
    }
    private static String clean(String text) { return Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("[\\r\\n]+", " ").replaceAll("\\s+", " ").trim(); }
    private static String amount(String text) { return new BigDecimal(text).setScale(2).toPlainString(); }
    private static final class Price {
        final Label box; final String value; final boolean paid;
        Price(Label box, String value, boolean paid) { this.box = box; this.value = value; this.paid = paid; }
    }
    private static final class Anchor {
        final Label title; final Price price;
        Anchor(Label title, Price price) { this.title = title; this.price = price; }
    }
}
