package com.orderlab.takeout;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persists drafts, promo records, live quotes, dish thumbnails, and compare history
 * in app-private storage so data survives restarts.
 */
final class LocalOrderStore {
    private static final String FILE_NAME = "orderlab_state_v1.json";

    private LocalOrderStore() { }

    static final class DraftRecord {
        final String id;
        String source;
        String text;
        String dishImagePath;

        DraftRecord(String id, String source, String text, String dishImagePath) {
            this.id = id == null ? "" : id;
            this.source = source == null ? "" : source;
            this.text = text == null ? "" : text;
            this.dishImagePath = dishImagePath == null ? "" : dishImagePath;
        }
    }

    static final class AppState {
        int nextCapture = 1;
        final List<DraftRecord> drafts = new ArrayList<>();
        final List<PromoCodeCatalog.PromoEntry> promos = new ArrayList<>();
        final List<LivePriceQuoteParser.PlatformQuote> quotes = new ArrayList<>();
        final Map<String, String> dishImages = new LinkedHashMap<>();
        final List<LiveOrderImport.CheckoutBaseline> compareHistory = new ArrayList<>();
        LiveOrderImport.CheckoutBaseline lastCheckout;
    }

    static AppState load(Context context) {
        AppState state = new AppState();
        state.promos.addAll(PromoCodeCatalog.defaultEntries());
        File file = new File(context.getFilesDir(), FILE_NAME);
        if (!file.isFile()) return state;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] bytes = in.readAllBytes();
            Map<String, Object> root = SimpleJson.parseObject(new String(bytes, StandardCharsets.UTF_8));
            Long next = SimpleJson.asLong(root.get("nextCapture"));
            if (next != null && next >= 1) state.nextCapture = next.intValue();

            for (Object item : SimpleJson.asList(root.get("drafts"))) {
                Map<String, Object> map = SimpleJson.asObject(item);
                String id = SimpleJson.asString(map.get("id"), "");
                String text = SimpleJson.asString(map.get("text"), "");
                if (!id.isEmpty() && !text.isEmpty()) {
                    state.drafts.add(new DraftRecord(
                            id,
                            SimpleJson.asString(map.get("source"), ""),
                            text,
                            SimpleJson.asString(map.get("dishImagePath"), "")));
                }
            }

            List<Object> storedPromos = SimpleJson.asList(root.get("promos"));
            if (!storedPromos.isEmpty()) {
                List<PromoCodeCatalog.PromoEntry> loaded = new ArrayList<>();
                for (Object item : storedPromos) {
                    PromoCodeCatalog.PromoEntry entry = PromoCodeCatalog.PromoEntry.fromMap(SimpleJson.asObject(item));
                    if (entry != null) loaded.add(entry);
                }
                if (!loaded.isEmpty()) {
                    // Merge saved promo state with built-in defaults across app updates.
                    state.promos.clear();
                    state.promos.addAll(mergeWithDefaults(loaded));
                }
            }

            for (Object item : SimpleJson.asList(root.get("quotes"))) {
                LivePriceQuoteParser.PlatformQuote quote = LivePriceQuoteParser.PlatformQuote.fromMap(SimpleJson.asObject(item));
                if (quote != null && quote.kind == LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL) {
                    if (!quote.checkoutLines.isEmpty() && quote.finalTotalFen != null) {
                        List<String> cleanLines = new ArrayList<>();
                        for (String line : quote.checkoutLines) {
                            String c = LiveOrderText.sanitizeText(line);
                            if (!c.isEmpty() && !c.contains("[已脱敏]") && !c.matches(".*(?:先生|女士|小区|公寓|创建.*地点).*")) {
                                cleanLines.add(c);
                            }
                        }
                        CheckoutOfferAnalyzer.AuditResult audit = CheckoutOfferAnalyzer.analyze(
                                quote.platform, quote.finalTotalFen, quote.finalTotalFen, cleanLines);
                        Long opt = audit.totalExtraNetSaveFen > 0 ? audit.optimizedCheckoutFen : quote.optimizedTotalFen;
                        String summary = audit.totalExtraNetSaveFen > 0 ? audit.summary : quote.extraOffersSummary;
                        quote = new LivePriceQuoteParser.PlatformQuote(
                                quote.id, quote.platform, quote.merchant, quote.dishName, quote.dishImagePath,
                                quote.kind, quote.itemSubtotalFen, quote.deliveryFeeFen, quote.packingFeeFen,
                                quote.platformDiscountFen, quote.finalTotalFen, opt, summary, cleanLines,
                                quote.appliedPromoCodes, quote.capturedAtMillis, quote.sourceNote);
                    }
                    state.quotes.add(quote);
                }
            }

            Map<String, Object> images = SimpleJson.asObject(root.get("dishImages"));
            for (Map.Entry<String, Object> entry : images.entrySet()) {
                String path = SimpleJson.asString(entry.getValue(), "");
                if (!path.isEmpty()) state.dishImages.put(entry.getKey(), path);
            }

            Map<String, Object> chk = SimpleJson.asObject(root.get("lastCheckout"));
            if (!chk.isEmpty()) {
                Long total = SimpleJson.asLong(chk.get("currentTotalFen"));
                Long ts = SimpleJson.asLong(chk.get("capturedAtMillis"));
                state.lastCheckout = new LiveOrderImport.CheckoutBaseline(
                        SimpleJson.asString(chk.get("platform"), ""),
                        SimpleJson.asString(chk.get("merchant"), ""),
                        SimpleJson.asString(chk.get("dishName"), ""),
                        SimpleJson.asString(chk.get("dishImagePath"), ""),
                        total,
                        ts == null ? 0L : ts);
            }

            for (Object item : SimpleJson.asList(root.get("compareHistory"))) {
                Map<String, Object> h = SimpleJson.asObject(item);
                Long total = SimpleJson.asLong(h.get("currentTotalFen"));
                Long ts = SimpleJson.asLong(h.get("capturedAtMillis"));
                String merchant = SimpleJson.asString(h.get("merchant"), "");
                String dishName = SimpleJson.asString(h.get("dishName"), "");
                if (!merchant.isEmpty() && total != null) {
                    state.compareHistory.add(new LiveOrderImport.CheckoutBaseline(
                            SimpleJson.asString(h.get("platform"), ""),
                            merchant, dishName,
                            SimpleJson.asString(h.get("dishImagePath"), ""),
                            total, ts == null ? 0L : ts));
                }
            }
            // Auto-backfill searchable compareHistory from existing verified CHECKOUT_FINAL quotes & lastCheckout
            if (state.lastCheckout != null) recordCompareHistory(state, state.lastCheckout);
            for (LivePriceQuoteParser.PlatformQuote q : state.quotes) {
                if (q != null && q.kind == LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL
                        && !q.merchant.isEmpty() && !q.dishName.isEmpty() && q.finalTotalFen != null
                        && !q.dishName.matches("^(?:大份|中份|小份|微辣|特辣|不辣|中辣|咸甜|香辣)[,，、\\s].*")) {
                    // Do not overwrite an already-recorded baseline (e.g. lastCheckout) during backfill
                    if (!hasCompareHistoryMatch(state, q.merchant, q.dishName)) {
                        recordCompareHistory(state, new LiveOrderImport.CheckoutBaseline(
                                q.platform, q.merchant, q.dishName, q.dishImagePath, q.finalTotalFen, q.capturedAtMillis));
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall back cleanly to defaults if state file was corrupted.
        }
        return state;
    }

    static void save(Context context, AppState state) {
        if (context == null || state == null) return;
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("nextCapture", state.nextCapture);

        List<Map<String, Object>> draftMaps = new ArrayList<>();
        for (DraftRecord d : state.drafts) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", d.id);
            map.put("source", d.source);
            map.put("text", d.text);
            map.put("dishImagePath", d.dishImagePath);
            draftMaps.add(map);
        }
        root.put("drafts", draftMaps);

        List<Map<String, Object>> promoMaps = new ArrayList<>();
        for (PromoCodeCatalog.PromoEntry p : state.promos) promoMaps.add(p.toMap());
        root.put("promos", promoMaps);

        List<Map<String, Object>> quoteMaps = new ArrayList<>();
        for (LivePriceQuoteParser.PlatformQuote q : state.quotes) quoteMaps.add(q.toMap());
        root.put("quotes", quoteMaps);

        root.put("dishImages", state.dishImages);
        List<Map<String, Object>> historyMaps = new ArrayList<>();
        for (LiveOrderImport.CheckoutBaseline h : state.compareHistory) {
            if (h == null || h.merchant.isEmpty() || h.currentTotalFen == null) continue;
            Map<String, Object> hm = new LinkedHashMap<>();
            hm.put("platform", h.platform);
            hm.put("merchant", h.merchant);
            hm.put("dishName", h.dishName);
            hm.put("dishImagePath", h.dishImagePath);
            hm.put("currentTotalFen", h.currentTotalFen);
            hm.put("capturedAtMillis", h.capturedAtMillis);
            historyMaps.add(hm);
        }
        root.put("compareHistory", historyMaps);
        if (state.lastCheckout != null) {
            Map<String, Object> chk = new LinkedHashMap<>();
            chk.put("platform", state.lastCheckout.platform);
            chk.put("merchant", state.lastCheckout.merchant);
            chk.put("dishName", state.lastCheckout.dishName);
            chk.put("dishImagePath", state.lastCheckout.dishImagePath);
            if (state.lastCheckout.currentTotalFen != null) chk.put("currentTotalFen", state.lastCheckout.currentTotalFen);
            chk.put("capturedAtMillis", state.lastCheckout.capturedAtMillis);
            root.put("lastCheckout", chk);
        }

        File file = new File(context.getFilesDir(), FILE_NAME);
        File tmp = new File(context.getFilesDir(), FILE_NAME + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(SimpleJson.stringify(root).getBytes(StandardCharsets.UTF_8));
            out.flush();
            if (!tmp.renameTo(file)) {
                try (FileOutputStream direct = new FileOutputStream(file)) {
                    direct.write(SimpleJson.stringify(root).getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
        } catch (Exception ignored) { }
    }

    static void recordCompareHistoryIfAbsent(AppState state, LiveOrderImport.CheckoutBaseline entry) {
        if (state == null || entry == null || entry.merchant.isEmpty() || entry.currentTotalFen == null) return;
        if (!hasCompareHistoryMatch(state, entry.merchant, entry.dishName)) {
            recordCompareHistory(state, entry);
        }
    }

    static boolean hasCompareHistoryMatch(AppState state, String merchant, String dishName) {
        if (state == null || merchant == null || merchant.isEmpty()) return false;
        for (LiveOrderImport.CheckoutBaseline old : state.compareHistory) {
            if (LivePriceQuoteParser.merchantSimilarity(old.merchant, merchant) >= 0.70
                    && LivePriceQuoteParser.dishSimilarity(old.dishName, dishName) >= 0.55) {
                return true;
            }
        }
        return false;
    }

    static void recordCompareHistory(AppState state, LiveOrderImport.CheckoutBaseline entry) {
        if (state == null || entry == null || entry.merchant.isEmpty() || entry.currentTotalFen == null) return;
        for (int i = 0; i < state.compareHistory.size(); i++) {
            LiveOrderImport.CheckoutBaseline old = state.compareHistory.get(i);
            if (LivePriceQuoteParser.merchantSimilarity(old.merchant, entry.merchant) >= 0.70
                    && LivePriceQuoteParser.dishSimilarity(old.dishName, entry.dishName) >= 0.55) {
                if (entry.capturedAtMillis >= old.capturedAtMillis) {
                    String img = !entry.dishImagePath.isEmpty() ? entry.dishImagePath : old.dishImagePath;
                    state.compareHistory.set(i, new LiveOrderImport.CheckoutBaseline(
                            entry.platform, entry.merchant, entry.dishName, img,
                            entry.currentTotalFen, entry.capturedAtMillis));
                }
                return;
            }
        }
        state.compareHistory.add(0, entry);
        while (state.compareHistory.size() > 60) {
            state.compareHistory.remove(state.compareHistory.size() - 1);
        }
    }

    private static List<PromoCodeCatalog.PromoEntry> mergeWithDefaults(List<PromoCodeCatalog.PromoEntry> loaded) {
        List<PromoCodeCatalog.PromoEntry> merged = new ArrayList<>();
        for (PromoCodeCatalog.PromoEntry def : PromoCodeCatalog.defaultEntries()) {
            PromoCodeCatalog.PromoEntry matched = null;
            for (PromoCodeCatalog.PromoEntry existing : loaded) {
                if (def.platform.equals(existing.platform) && def.code.equals(existing.code)) {
                    matched = existing;
                    break;
                }
            }
            merged.add(matched != null ? matched : def);
        }
        return merged;
    }
}
