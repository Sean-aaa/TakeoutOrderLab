package com.orderlab.takeout;

import java.text.Normalizer;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Store identity and navigation evidence shared by accessibility and OCR. */
final class StoreNavigation {
    private StoreNavigation() {}

    private static final String DELIVERY = "专人直送|专人专送|商家自配送?|商家配送|商家自送|商家专送|平台配送|平台专送|美团快送|美团专送|蜂鸟专送|蜂鸟即配|准时达|骑手配送|配送服务|外卖配送|到店自取|送货上门|无需配送";
    private static final Pattern BADGE = Pattern.compile("^(?:淘宝闪购|闪购|美团外卖|饿了么|美团|购)(?:[·|:•-]*)");
    private static final Pattern LOGISTICS = Pattern.compile("^(?:" + DELIVERY + ")[·|:•-]*|[·|:•-]*(?:" + DELIVERY + ")$");
    private static final Pattern BRANCH = Pattern.compile("\\(([^()]{1,24}店)\\)$");
    private static final Pattern NON_NAME = Pattern.compile("^(?:当前门店|商家|门店|店铺|店铺名称|配送|外卖|自取|专送|直送|闪购|外送|进店|订单详情|去结算|立即支付|确认订单|打包费|搜索|搜索结果|更多|查看全部|预计时间|选择送达时间|超值外卖送到家|外卖到家|.*分钟送达|约?\\d+个结果)$|^(?:查找|仍然搜索|猜你喜欢|搜索建议|历史搜索|搜索发现|综合排序|附近暂无|预计送达|收货地址|送达时间|配送费|已优惠|合计|饭价簿)|[¥￥×]|1[3-9]\\d{9}");

    static String name(String raw) {
        if (raw == null) return "";
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .replaceAll("(?<=[\\p{IsHan}])\\s+(?=[\\p{IsHan}])", "")
                .replaceAll("^[\\s|丨·•]+|[\\s>›❯→»|丨]+$", "");
        if (s.matches("^(专人直送|商家自配送?|商家配送|平台专送|骑手配送).*(赠送|赠达|准时|悦享|赔付|送达|送餐|尊享|优享|赔送|配送).*")) return "";
        s = LOGISTICS.matcher(s).replaceAll("").trim();
        s = BADGE.matcher(s).replaceFirst("").trim();
        s = LOGISTICS.matcher(s).replaceAll("").trim();
        s = s.replaceAll("[\\s>›❯→»|丨]+$", "");
        if (s.length() < 2 || s.length() > 42 || NON_NAME.matcher(s).find()
                || !s.matches(".*[\\p{IsHan}a-zA-Z].*")) return "";
        return s;
    }

    static String keyword(String raw) {
        String base = name(raw).replaceFirst("\\([^()]{1,24}\\)$", "").trim();
        String core = base.split("[·•・]", 2)[0].trim();
        return core.length() >= 2 ? core : base;
    }

    static String branch(String raw) {
        Matcher m = BRANCH.matcher(name(raw));
        return m.find() ? m.group(1) : "";
    }

    static boolean matches(String target, String candidate) {
        String a = keyword(target), b = keyword(candidate);
        if (a.length() < 2 || b.length() < 2) return false;
        String t = branch(target), c = branch(candidate);
        if (!t.isEmpty() && !c.isEmpty() && !t.equals(c)) return false;
        if (a.equalsIgnoreCase(b)) return true;
        if (Math.min(a.length(), b.length()) < 3) return false;
        if (a.startsWith(b) || b.startsWith(a)) return true;
        return LivePriceQuoteParser.merchantSimilarity(a, b) >= 0.78
                && !a.contains(b) && !b.contains(a);
    }

    static boolean suggestions(List<String> lines) {
        if (lines == null) return false;
        for (String line : lines) {
            if (line == null) continue;
            String s = line.replaceAll("\\s+", "");
            if (s.matches(".*约?\\d+个结果.*") || s.startsWith("查找“") || s.startsWith("查找\"")
                    || s.contains("超值外卖送到家") || s.contains("附近暂无你要找的商家")
                    || s.contains("搜索发现") || s.contains("搜宝贝")) return true;
        }
        return false;
    }

    static boolean outsideStore(List<String> lines) {
        if (suggestions(lines)) return true;
        if (lines != null) for (String s : lines) {
            if (s != null && s.matches(".*(综合排序|销量最高|距离优先|红包最大|社群福利|限量叠加红包|搜索结果|附近商家|领券中心).*")) return true;
        }
        return false;
    }

    static boolean menu(List<String> lines) {
        if (lines == null || outsideStore(lines) || OrderPageRules.isCheckoutPreviewScreen(lines)) return false;
        boolean order = false, meta = false, cart = false;
        for (String line : lines) {
            if (line == null) continue;
            String s = line.replaceAll("\\s+", "");
            order |= s.matches("^(点餐|点菜|商品|菜单|外送|点单)(评价.*|商家.*)?$");
            meta |= s.startsWith("评价") || s.equals("商家") || s.contains("好友拼单")
                    || s.matches("^(点餐|点菜|商品|菜单|外送|点单)评价.*");
            cart |= s.contains("去结算") || s.contains("加入购物车") || s.contains("选好了");
        }
        return (order && meta) || (cart && (order || meta));
    }

    static boolean confirmsStore(List<String> lines, String target, boolean tappedCard) {
        if (!menu(lines) || keyword(target).isEmpty()) return false;
        boolean matched = false;
        for (String s : lines) {
            if (s == null || s.contains("刚刚搜过") || s.contains("为你找到")) continue;
            if (matches(target, s)) matched = true;
            else if (!branch(s).isEmpty()) return false;
        }
        // Some WebViews hide the title after scrolling. Only trust a prior matched card with a real menu.
        return matched || tappedCard;
    }

    static boolean queryVisible(List<ReceiptRows.Label> rows, int height, String query) {
        if (query == null || query.isBlank() || height <= 0) return false;
        String text = query.replaceAll("\\s+", "");
        for (ReceiptRows.Label row : rows) {
            if (row.top >= height * .14 || row.bottom > height * .17) continue;
            String label = row.text.replaceAll("\\s+", "");
            if (label.equals(text) || label.equals(text + "搜索")) return true;
        }
        return false;
    }

    static boolean multiplePortions(List<String> lines) {
        for (String line : lines) {
            if (line != null && line.trim().matches("^(?:[×xX*]|数量[:：]?)\\s*(?:[2-9]|[1-9][0-9]{1,2})$")) return true;
        }
        return false;
    }

    static boolean dishField(List<String> lines, boolean confirmed, boolean openedSearch) {
        if (!confirmed || !openedSearch || lines == null || outsideStore(lines)) return false;
        for (String line : lines) {
            if (line != null && line.matches(".*(想吃什么|本店热销|本店搜索|搜索本店|搜本店|店内搜索|搜索店内|店内商品|搜索菜品|搜索商品名|请输入商品名|搜菜品|搜索菜名|店内热搜).*")) return true;
        }
        return false;
    }
}
