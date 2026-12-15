package com.orderlab.takeout;

import java.util.List;

/** Distinguish the profile shortcuts, the order category strip and badges on individual orders. */
final class TaobaoOrderNavigation {
    private TaobaoOrderNavigation() {}

    static String label(String text) {
        return text.replaceAll("[\\s,，、:：]", "").replace("按钮", "").replace("标签", "");
    }

    static boolean selected(String text) {
        return label(text).matches("(?:淘宝)?闪购已选中|已选中(?:淘宝)?闪购");
    }

    static boolean flash(String text) {
        return label(text).matches("(?:淘宝)?闪购(?:未选中)?|未选中(?:淘宝)?闪购") || selected(text);
    }

    static boolean orderPage(List<String> lines) {
        boolean orders = false, categories = false;
        for (String s : lines) {
            String t = label(s);
            orders |= t.contains("搜索订单") || t.startsWith("全部订单");
            categories |= t.matches("(购物|飞猪|待发货|待收货|退款/售后)(已选中|未选中)?");
        }
        return orders && categories;
    }

    static boolean profile(List<String> lines) {
        boolean mine = false, shortcut = false;
        for (String s : lines) {
            mine |= s.contains("我的订单") || s.contains("我的淘宝");
            shortcut |= s.contains("待收货") || s.contains("待发货") || s.contains("待评价");
        }
        return mine && shortcut && !orderPage(lines);
    }

    static ReceiptRows.Label next(List<ReceiptRows.Label> rows, List<String> lines, int w, int h,
                                  boolean flashOpened) {
        boolean orders = orderPage(lines);
        if (w <= 0 || h <= 0 || (!orders && !profile(lines))) return null;
        int lowerEdge = (int) (h * .195);
        for (ReceiptRows.Label r : rows) {
            if (r.top > h * .12 && label(r.text).startsWith("全部订单")) lowerEdge = Math.min(lowerEdge, r.top);
        }
        ReceiptRows.Label best = null;
        for (ReceiptRows.Label r : rows) {
            String t = label(r.text);
            if (r.left < 0 || r.right > w || r.right <= r.left || r.bottom <= r.top || r.bottom > h) continue;
            if (orders) {
                if (r.top < h * .045 || r.top >= lowerEdge || r.left > w * .75 || !flash(t)) continue;
                if (selected(t)) return null;
                if (flashOpened && !t.contains("未选中")) continue;
            } else if (!t.matches("(?:\\d+)?待收货(?:\\d+\\+?)?") || r.top < h * .15 || r.bottom > h * .86) {
                continue;
            }
            if (best == null || r.top < best.top) best = r;
        }
        return best;
    }
}
