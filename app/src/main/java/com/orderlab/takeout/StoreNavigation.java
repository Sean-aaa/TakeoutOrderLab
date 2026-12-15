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
        String base = name(raw).replaceFirst("\\([^()]{1,24}\\)?$", "").trim();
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

    // Compare brands only while choosing Meituan delivery cards. Keep strict branch checks elsewhere.
    private static String brand(String raw) {
        return keyword(raw).replaceAll("\\s+", "").replaceFirst("^(...+?)(?:意式餐厅|西餐厅)$", "$1");
    }

    static String cardName(String raw) {
        return name(raw.replaceFirst("\\s*(外卖|闪购|到店|团购)$", ""));
    }

    // A coupon deep link can land on the results directly, without an observed search click.
    static boolean meituanResults(List<String> lines) {
        boolean sort = false, tabs = false, fees = false;
        for (String line : lines) {
            String s = line.replaceAll("\\s+", "");
            if (s.matches(".*(确认订单|提交订单|去支付|立即支付|确认付款|去结算|加入购物车|领券中心|输入商品名).*")) return false;
            sort |= s.contains("综合排序") || s.contains("距离优先");
            tabs |= s.contains("问小团") || s.contains("大家还在搜") || s.equals("地图")
                    || s.contains("团购") || s.equals("点评");
            fees |= s.matches(".*(起送|免配送费|配送[¥￥]).*");
        }
        return sort && (tabs || fees);
    }

    // Keep the title rectangle separate from any coupons/products inside a grouped card.
    static ReceiptRows.Label meituanTitle(List<ReceiptRows.Label> rows, int w, int h, String target) {
        java.util.ArrayList<ReceiptRows.Label> normalized = new java.util.ArrayList<>();
        for (ReceiptRows.Label row : rows) {
            String s = Normalizer.normalize(row.text, Normalizer.Form.NFKC).replaceAll("\\s+", "");
            if (s.matches(".*(也喜欢|为您推荐|大家还在搜|确认收货|立即支付|提交订单|去结算).*")) continue;
            boolean grouped = row.bottom - row.top > w * .105;
            if (s.matches(".*(到店|堂食|团购).*") && s.startsWith(brand(target))) continue;
            String title = s.replaceFirst("^(?:商家名称|店铺名称)[:：]?", "")
                    .replaceFirst("^(.{2,42}?\\([^()]{1,24}店\\)).*$", "$1")
                    .replaceFirst("[,，·|]*(外卖|闪购|按钮|进店)([,，·|].*)?$", "")
                    .replaceFirst("[,，·|]+$", "");
            if (!brand(target).isEmpty() && brand(target).equalsIgnoreCase(brand(title))
                    && row.top > h * .14 && row.left < w * .60 && row.right > 0) {
                if (grouped && (row.right - row.left < w * .45 || !s.matches(".*(月售|起送|免配送费|外卖).*"))) continue;
                boolean delivery = s.matches(".*(起送|免配送费|外卖|配送[¥￥]).*");
                int left = grouped ? Math.max(row.left, w * 18 / 100) : row.left;
                int right = Math.min(row.right, w * 79 / 100);
                int bottom = grouped ? Math.min(row.bottom, row.top + w * 8 / 100) : row.bottom;
                if (right <= left || bottom <= row.top || bottom > h) continue;
                for (ReceiptRows.Label peer : rows) {
                    if (peer == row || peer.left < row.right - w*.02 || peer.left > row.right + w*.07
                            || Math.abs(peer.top - row.top) > w*.035) continue;
                    String part = Normalizer.normalize(peer.text, Normalizer.Form.NFKC).replaceAll("\\s+", "");
                    if (branch(title).isEmpty() && part.matches("\\([^()]{1,24}店\\)")) title += part;
                }
                normalized.add(new ReceiptRows.Label(title + (delivery ? "外卖" : ""), left, row.top, right, bottom));
            } else if (!grouped) {
                normalized.add(new ReceiptRows.Label(s.replaceFirst("[,，]?按钮$", ""), row.left, row.top, row.right, row.bottom));
            }
        }
        return deliveryCard(normalized, w, h, target, true);
    }

    static ReceiptRows.Label deliveryCard(List<ReceiptRows.Label> rows, int width, int height,
                                          String target, boolean meituan) {
        String wanted = brand(target);
        if (wanted.isEmpty() || width <= 0 || height <= 0) return null;
        ReceiptRows.Label best = null;
        int rank = 0;
        for (ReceiptRows.Label r : rows) {
            String text = r.text.trim();
            if (r.top < height * .16 || r.bottom > height * .86 || r.left > width * .62
                    || text.matches(".*(搜索结果|仍然搜索|也喜欢|为您推荐|大家还在搜|月售|起送|[¥￥]).*")
                    || text.endsWith("到店") || text.endsWith("团购")) continue;
            String candidate = cardName(text);
            boolean exact = matches(target, candidate);
            boolean same = wanted.equalsIgnoreCase(brand(candidate));
            if (meituan ? !same : (!exact && !same)) continue;
            boolean delivery = text.endsWith("外卖") || text.endsWith("闪购");
            boolean dineIn = false;
            int rowCenterY = (r.top + r.bottom) / 2;
            int badgeTolY = Math.max(55, (int) (width * .065));
            for (ReceiptRows.Label peer : rows) {
                if (peer == r || peer.left < width * .68
                        || Math.abs((peer.top + peer.bottom) / 2 - rowCenterY) > badgeTolY) continue;
                String badge = peer.text.replaceAll("\\s+", "");
                dineIn |= badge.matches("到店|团购|堂食");
                delivery |= badge.matches("外卖|闪购|配送|商家自配送?|闪购准时达|美团专送|美团快送");
            }
            if (dineIn) continue;
            if (!delivery) {
                // Small badges are sometimes lost by OCR. The fee line below the title also identifies delivery.
                int feeMaxY = r.bottom + Math.max(120, (int) (height * .06));
                for (ReceiptRows.Label peer : rows) {
                    if (peer == r || peer.top < r.top || peer.top > feeMaxY) continue;
                    String pText = peer.text.replaceAll("\\s+", "");
                    if (pText.matches(".*(起送|免配送费|配送[¥￥]|配送约|满\\d+免配送).*")) {
                        delivery = true;
                        break;
                    }
                }
            }
            if (meituan && !delivery) continue;
            int priority = (!meituan && exact ? 6 : 0) + (same ? 4 : 0) + (delivery ? 2 : 0) + 1;
            if (priority > rank || (priority == rank && r.top < best.top)) {
                best = r;
                rank = priority;
            }
        }
        return best;
    }

    // Unqualified names are meaningful only in the shop header, above the menu tabs.
    static boolean wrongHeader(List<ReceiptRows.Label> rows, int h, String selected) {
        if (h <= 0) return false;
        int tabs = (int) (h * .30);
        for (ReceiptRows.Label row : rows) {
            if (row.text.matches("^(点菜|点餐|菜单|点单|商品)$")) tabs = Math.min(tabs, row.top);
        }
        for (ReceiptRows.Label row : rows) {
            if (row.top < h * .055 || row.bottom > tabs || row.bottom - row.top < h * .014) continue;
            String title = name(row.text);
            if (!title.matches(".{2,24}(餐厅|饭店|饭馆|烧烤|小吃|面馆|火锅|奶茶|咖啡|汉堡|炸鸡|烤肉|披萨|甜品|厨房|大排档)")) continue;
            if (brand(selected).equalsIgnoreCase(brand(title)) || matches(selected, title)) return false;
            return true;
        }
        return false;
    }

    static boolean conflictingTitle(List<String> lines, String selected) {
        for (String line : lines) {
            if (line == null || line.contains("刚刚搜过") || line.contains("为你找到")) continue;
            String title = name(line);
            if (branch(title).isEmpty() || keyword(title).isEmpty()) continue;
            if (!brand(title).equalsIgnoreCase(brand(selected)) && !matches(selected, title)) return true;
            String a = branch(selected).replaceAll("\\s+", ""), b = branch(title).replaceAll("\\s+", "");
            if (!a.isEmpty() && !a.equals(b)) return true;
        }
        return false;
    }

    static boolean checkoutAllowed(List<String> lines, boolean confirmed, boolean added,
                                   boolean taobaoQuote, int attempts, long elapsed) {
        if (!confirmed || attempts >= 2 || (attempts > 0 && elapsed < 2800)
                || outsideStore(lines) || OrderPageRules.isCheckoutPreviewScreen(lines)) return false;
        for (String line : lines) {
            if (line != null && line.matches(".*(确认订单|提交订单|去支付|立即支付|确认付款|确认下单|去付款).*")) return false;
        }
        return added || (taobaoQuote && menu(lines));
    }

    static boolean dishPresent(List<String> lines, String dish) {
        if (dish == null || dish.isBlank()) return false;
        for (String line : lines) {
            if (line == null || line.matches(".*(饭价簿|支付|优惠|配送|到手价).*")) continue;
            String item = line.replaceFirst("[¥￥].*$", "").replaceFirst("[×xX*]\\s*\\d+$", "").trim();
            if (item.length() >= 2 && item.length() >= dish.length() * .5
                    && LivePriceQuoteParser.dishSimilarity(dish, item) >= .72) return true;
        }
        return false;
    }

    static boolean suggestions(List<String> lines) {
        if (lines == null) return false;
        boolean flashBanner = false;
        boolean hasStoreResultCards = false;
        for (String line : lines) {
            if (line == null) continue;
            String s = line.replaceAll("\\s+", "");
            if (s.matches(".*约?\\d+个结果.*") || s.startsWith("查找“") || s.startsWith("查找\"")
                    || s.contains("附近暂无你要找的商家")
                    || s.contains("搜索发现") || s.contains("搜宝贝")) return true;
            if (s.contains("超值外卖送到家")) flashBanner = true;
            if (s.matches(".*(起送|免配送费|配送约|月售\\d+).*") || s.equals("外卖红包")) {
                hasStoreResultCards = true;
            }
        }
        return flashBanner && !hasStoreResultCards;
    }

    static boolean outsideStore(List<String> lines) {
        if (suggestions(lines)) return true;
        if (lines != null) for (String s : lines) {
            if (s != null && s.matches(".*(超值外卖送到家|外卖红包|综合排序|销量最高|距离优先|红包最大|社群福利|限量叠加红包|搜索结果|附近商家|领券中心).*")) return true;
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
        if (conflictingTitle(lines, target)) return false;
        boolean matched = false;
        for (String s : lines) {
            if (s == null || s.contains("刚刚搜过") || s.contains("为你找到")) continue;
            if (matches(target, s) || (!branch(s).isEmpty()
                    && brand(target).equalsIgnoreCase(brand(s)))) matched = true;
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
