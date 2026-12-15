package com.orderlab.takeout;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LiveOrderImport extends AccessibilityService {
    private static final String TAOBAO = "com.taobao.taobao";
    private static final String MEITUAN = "com.sankuai.meituan";
    private static final long CHECK_INTERVAL = 700;
    private static final int MAX_SCROLL_ATTEMPTS_PER_VIEW = 3;
    private static final long OPEN_TARGET_TIMEOUT = 65_000;
    private static final long PRICE_PANEL_TIMEOUT = 3_200;
    private static final int MAX_DETAIL_SCROLLS = 6;
    private static final int MAX_VISUAL_SCROLLS = 8;
    private static final int MAX_VISUAL_START_ATTEMPTS = 4;
    private static final String DIAGNOSTICS = "OrderLabLive";
    private static LiveOrderImport connected;
    private static Result pendingResult;
    private static String lastTargetPackage = "";
    private static String pendingBouncePackage = "";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService visualWorker = Executors.newSingleThreadExecutor();
    private final Runnable checkScreen = this::checkScreen;
    private Session session;
    private View overlayPill;

    public static final class CheckoutBaseline {
        public final String platform;
        public final String merchant;
        public final String dishName;
        public final String dishImagePath;
        public final Long currentTotalFen;
        public final long capturedAtMillis;

        public CheckoutBaseline(String platform, String merchant, String dishName,
                                String dishImagePath, Long currentTotalFen, long capturedAtMillis) {
            this.platform = platform == null ? "" : platform;
            this.merchant = merchant == null ? "" : merchant;
            this.dishName = dishName == null ? "" : dishName;
            this.dishImagePath = dishImagePath == null ? "" : dishImagePath;
            this.currentTotalFen = currentTotalFen;
            this.capturedAtMillis = capturedAtMillis;
        }
    }

    public static final class Result {
        public final String resultKind; // "orders", "promo", "reprice", "onetap", "checkout_compare"
        public final String status;
        public final String source;
        public final List<String> records;
        public final List<String> recordSources;
        public final Map<String, String> dishImages;
        public final PromoCodeCatalog.PromoEntry updatedPromo;
        public final List<PromoCodeCatalog.PromoEntry> updatedPromos;
        public final LivePriceQuoteParser.PlatformQuote liveQuote;
        public final List<LivePriceQuoteParser.PlatformQuote> liveQuotes;
        public final List<String> capturedScreenLines;
        public final CheckoutBaseline checkoutBaseline;

        private Result(String resultKind, String status, String source, List<String> records,
                       List<String> recordSources, Map<String, String> dishImages,
                       PromoCodeCatalog.PromoEntry updatedPromo,
                       List<PromoCodeCatalog.PromoEntry> updatedPromos,
                       LivePriceQuoteParser.PlatformQuote liveQuote,
                       List<LivePriceQuoteParser.PlatformQuote> liveQuotes,
                       List<String> capturedScreenLines,
                       CheckoutBaseline checkoutBaseline) {
            this.resultKind = resultKind;
            this.status = status;
            this.source = source;
            this.records = List.copyOf(records);
            this.recordSources = recordSources == null ? Collections.emptyList() : List.copyOf(recordSources);
            this.dishImages = dishImages == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(dishImages));
            this.updatedPromo = updatedPromo;
            this.updatedPromos = updatedPromos == null ? Collections.emptyList() : List.copyOf(updatedPromos);
            this.liveQuote = liveQuote;
            this.liveQuotes = liveQuotes == null ? Collections.emptyList() : List.copyOf(liveQuotes);
            this.capturedScreenLines = capturedScreenLines == null ? Collections.emptyList() : List.copyOf(capturedScreenLines);
            this.checkoutBaseline = checkoutBaseline;
        }
    }

    private static OneTapPipeline activePipeline;

    private static final class OneTapPipeline {
        final boolean checkoutCompareMode;
        final List<PipelineStep> steps = new ArrayList<>();
        int stepIndex = 0;
        final List<String> records = new ArrayList<>();
        final List<String> recordSources = new ArrayList<>();
        final Map<String, String> dishImages = new LinkedHashMap<>();
        final List<PromoCodeCatalog.PromoEntry> updatedPromos = new ArrayList<>();
        final List<LivePriceQuoteParser.PlatformQuote> liveQuotes = new ArrayList<>();
        final Set<String> capturedLines = new LinkedHashSet<>();
        String targetMerchant = "";
        String targetDish = "";
        long targetBaseFen = 0L;
        boolean harvestedFreshTarget = false;
        boolean enteredTaobaoStoreFromPromo = false;
        CheckoutBaseline checkoutBaseline;

        OneTapPipeline(boolean checkoutCompareMode) {
            this.checkoutCompareMode = checkoutCompareMode;
        }
    }

    private static final class PipelineStep {
        final Mode mode;
        final String packageName;
        final String promoCode;
        final int orderLimit;

        PipelineStep(Mode mode, String packageName, String promoCode, int orderLimit) {
            this.mode = mode;
            this.packageName = packageName;
            this.promoCode = promoCode;
            this.orderLimit = orderLimit;
        }
    }

    public static void clearOverlayPill() {
        if (connected != null) connected.handler.post(connected::hideOverlayPill);
    }

    public static String consumePendingBouncePackage() {
        String pkg = pendingBouncePackage;
        pendingBouncePackage = "";
        return pkg;
    }

    public static String lastObservedTargetPackage() {
        return lastTargetPackage;
    }

    public static String currentStageLabel() {
        Session run = connected == null ? null : connected.session;
        if (run == null) return "";
        String app = run.packageName.isEmpty() ? "当前外卖页"
                : (TAOBAO.equals(run.packageName) ? "淘宝闪购" : "美团");
        switch (run.mode) {
            case INSPECT_CHECKOUT: return "正在识别当前订单店名、菜品与价格…";
            case IMPORT_ORDERS: return "正在读取" + app + "历史订单…";
            case PROMO_CLAIM: return "正在核对" + app + "多条叠加优惠…";
            case REPRICE_QUOTE: return "正在进入" + app + "结算页实测价格…";
            case GO_TO_ORDER: return "正在带你前往" + app + "最优惠下单页…";
            default: return "正在自动比价…";
        }
    }

    /**
     * Current-checkout comparison mode: reads the open Meituan/Taobao checkout screen
     * (store name, dish name, thumbnail, and total), checks stackable promo codes,
     * and compares against the other platform.
     */
    public static boolean startCurrentCheckoutCompare(Context context) {
        if (connected == null || connected.session != null) return false;
        boolean hasTaobao = context.getPackageManager().getLaunchIntentForPackage(TAOBAO) != null;
        boolean hasMeituan = context.getPackageManager().getLaunchIntentForPackage(MEITUAN) != null;
        if (!hasTaobao && !hasMeituan) return false;

        OneTapPipeline pipeline = new OneTapPipeline(true);
        // Step 1 inspects whichever target checkout app is open (auto-reopening lastTargetPackage if known)
        String initialPkg = Set.of(TAOBAO, MEITUAN).contains(lastTargetPackage) ? lastTargetPackage : "";
        pipeline.steps.add(new PipelineStep(Mode.INSPECT_CHECKOUT, initialPkg, "", 1));
        activePipeline = pipeline;
        return connected.launchNextPipelineStep(context, true);
    }

    /**
     * Single-button "省" automated workflow:
     * Reads recent orders, checks 188906 / 11525 stackable vouchers, re-checks prices, and displays results.
     */
    public static boolean startOneTapSaveFlow(Context context, String fallbackMerchant, String fallbackDish) {
        if (connected == null || connected.session != null) return false;
        boolean hasTaobao = context.getPackageManager().getLaunchIntentForPackage(TAOBAO) != null;
        boolean hasMeituan = context.getPackageManager().getLaunchIntentForPackage(MEITUAN) != null;
        if (!hasTaobao && !hasMeituan) return false;

        OneTapPipeline pipeline = new OneTapPipeline(false);
        pipeline.targetMerchant = fallbackMerchant == null ? "" : fallbackMerchant.trim();
        pipeline.targetDish = fallbackDish == null ? "" : fallbackDish.trim();

        if (hasMeituan) {
            pipeline.steps.add(new PipelineStep(Mode.IMPORT_ORDERS, MEITUAN, "", 2));
        }
        if (hasTaobao) {
            pipeline.steps.add(new PipelineStep(Mode.IMPORT_ORDERS, TAOBAO, "", 2));
        }
        if (hasMeituan) {
            pipeline.steps.add(new PipelineStep(Mode.PROMO_CLAIM, MEITUAN, PromoCodeCatalog.MEITUAN_STACK_CODE, 1));
            pipeline.steps.add(new PipelineStep(Mode.REPRICE_QUOTE, MEITUAN, PromoCodeCatalog.MEITUAN_STACK_CODE, 1));
        }
        if (hasTaobao) {
            pipeline.steps.add(new PipelineStep(Mode.PROMO_CLAIM, TAOBAO, PromoCodeCatalog.TAOBAO_STACK_CODE, 1));
            pipeline.steps.add(new PipelineStep(Mode.REPRICE_QUOTE, TAOBAO, PromoCodeCatalog.TAOBAO_STACK_CODE, 1));
        }
        activePipeline = pipeline;
        return connected.launchNextPipelineStep(context, true);
    }

    private boolean launchNextPipelineStep(Context context, boolean fromForegroundActivity) {
        OneTapPipeline pipeline = activePipeline;
        if (pipeline == null) return false;
        while (pipeline.stepIndex < pipeline.steps.size()) {
            PipelineStep step = pipeline.steps.get(pipeline.stepIndex++);
            if ((step.mode == Mode.REPRICE_QUOTE || step.mode == Mode.PROMO_CLAIM)
                    && StoreNavigation.keyword(pipeline.targetMerchant).isEmpty()) {
                continue;
            }
            // Check if target app is already active on screen so we don't need a cross-app Activity bounce!
            AccessibilityNodeInfo currentRoot = getRootInActiveWindow();
            String currentPkg = currentRoot == null || currentRoot.getPackageName() == null ? "" : currentRoot.getPackageName().toString();
            boolean alreadyInTarget = !step.packageName.isEmpty() && step.packageName.equals(currentPkg);
            boolean needLaunch = !step.packageName.isEmpty() && !alreadyInTarget;

            boolean started;
            if (step.mode == Mode.INSPECT_CHECKOUT) {
                started = startInspectCheckoutInternal(context, step.packageName, fromForegroundActivity, true);
            } else if (step.mode == Mode.IMPORT_ORDERS) {
                started = startInternal(context, step.packageName, step.orderLimit, false,
                        TAOBAO.equals(step.packageName) && canReadCurrentTaobaoImage(), true, needLaunch, fromForegroundActivity);
            } else if (step.mode == Mode.PROMO_CLAIM) {
                PromoCodeCatalog.PromoEntry entry = PromoCodeCatalog.defaultEntries().stream()
                        .filter(e -> step.promoCode.equals(e.code)).findFirst().orElse(null);
                started = entry != null && startPromoClaimInternal(context, entry, pipeline.targetMerchant,
                        pipeline.targetBaseFen, true, needLaunch, fromForegroundActivity);
            } else {
                String platLabel = MEITUAN.equals(step.packageName) ? OrderAnalysis.MEITUAN : OrderAnalysis.TAOBAO_ELEME;
                List<String> codes = step.promoCode.isEmpty() ? Collections.emptyList() : List.of(step.promoCode);
                started = startLiveRepriceInternal(context, platLabel, pipeline.targetMerchant, pipeline.targetDish,
                        codes, true, needLaunch, fromForegroundActivity);
            }
            if (started) {
                String stageText = currentStageLabel();
                if (!stageText.isEmpty()) showSwitchOverlayPill("饭价簿 · " + stageText, getPackageName());
                Log.d(DIAGNOSTICS, "pipeline step=" + pipeline.stepIndex + "/" + pipeline.steps.size()
                        + " mode=" + step.mode + " pkg=" + step.packageName + " alreadyInTarget=" + alreadyInTarget);
                return true;
            }
        }
        finishPipeline(pipeline.checkoutCompareMode ? "已完成当前页双平台比价" : "已完成一键双平台叠加比价", true);
        return true;
    }

    private void launchAppReliably(Context context, String packageName, boolean fromForegroundActivity) {
        if (packageName == null || packageName.isEmpty()) return;
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) return;
        if (fromForegroundActivity) {
            pendingBouncePackage = "";
            context.startActivity(launch);
            return;
        }
        // HyperOS allows AccessibilityService -> own MainActivity (ACTION_MAIN), and foreground MainActivity -> Meituan/Taobao!
        // Bounce cleanly through MainActivity so cross-platform switches run 100% automatically.
        pendingBouncePackage = packageName;
        Log.d(DIAGNOSTICS, "trampoline via MainActivity to launch " + packageName);
        try {
            startActivity(buildReturnToMainIntent());
        } catch (RuntimeException ignored) { }
        String appName = MEITUAN.equals(packageName) ? "美团" : "淘宝闪购";
        handler.postDelayed(() -> {
            if (!packageName.equals(pendingBouncePackage) || session == null) return;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            String active = root == null || root.getPackageName() == null ? "" : root.getPackageName().toString();
            if (!packageName.equals(active)) {
                Log.d(DIAGNOSTICS, "fallback overlay pill for " + packageName);
                showSwitchOverlayPill("饭价簿 · 点此切去" + appName + "继续比价", getPackageName());
            } else {
                pendingBouncePackage = "";
            }
        }, 2_200);
    }

    private void showSwitchOverlayPill(String labelText, String targetPackage) {
        handler.post(() -> {
            hideOverlayPill();
            try {
                WindowManager wm = getSystemService(WindowManager.class);
                if (wm == null) return;
                float density = getResources().getDisplayMetrics().density;
                TextView pill = new TextView(this);
                pill.setText(labelText);
                pill.setTextSize(11.5f);
                pill.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                pill.setTextColor(0xFF222222);
                pill.setGravity(Gravity.CENTER);
                int padH = Math.round(12 * density);
                int padV = Math.round(5 * density);
                pill.setPadding(padH, padV, padH, padV);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0xFFFFD100);
                bg.setCornerRadius(16 * density);
                bg.setStroke(Math.round(1.5f * density), 0xFFFFFFFF);
                pill.setBackground(bg);
                pill.setElevation(6 * density);
                pill.setOnClickListener(v -> {
                    hideOverlayPill();
                    Intent intent = getPackageName().equals(targetPackage)
                            ? buildReturnToMainIntent()
                            : getPackageManager().getLaunchIntentForPackage(targetPackage);
                    if (intent != null) {
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                        try { startActivity(intent); } catch (RuntimeException ignored) { }
                    }
                });
                // Keep touchable (WITHOUT FLAG_NOT_TOUCHABLE) so Android/HyperOS honors BAL_ALLOW_NON_APP_VISIBLE_WINDOW
                // for automatic cross-app trampoline & returning to MainActivity! Keep it ultra-slim at top status-bar area.
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.y = Math.round(2 * density);
                wm.addView(pill, lp);
                overlayPill = pill;
            } catch (RuntimeException ignored) { }
        });
    }

    private void hideOverlayPill() {
        View existing = overlayPill;
        overlayPill = null;
        if (existing == null) return;
        try {
            WindowManager wm = getSystemService(WindowManager.class);
            if (wm != null) wm.removeViewImmediate(existing);
        } catch (RuntimeException ignored) { }
    }

    private Intent buildReturnToMainIntent() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            return launch;
        }
        return new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
    }

    private void advanceOrFinishPipeline(String stageSummary, boolean allowContinue) {
        OneTapPipeline pipeline = activePipeline;
        if (pipeline == null) return;
        if (!allowContinue || pipeline.stepIndex >= pipeline.steps.size()) {
            finishPipeline(stageSummary, true);
            return;
        }
        handler.postDelayed(() -> {
            if (activePipeline == pipeline && session == null) {
                launchNextPipelineStep(this, false);
            }
        }, 550);
    }

    private void finishPipeline(String reason, boolean returnToApp) {
        OneTapPipeline pipeline = activePipeline;
        activePipeline = null;
        pendingBouncePackage = "";
        if (pipeline == null) {
            hideOverlayPill();
            return;
        }
        String kind = pipeline.checkoutCompareMode ? "checkout_compare" : "onetap";
        pendingResult = new Result(
                kind, reason, "双平台比价",
                pipeline.records, pipeline.recordSources, pipeline.dishImages,
                null, pipeline.updatedPromos,
                null, pipeline.liveQuotes,
                new ArrayList<>(pipeline.capturedLines),
                pipeline.checkoutBaseline);
        Log.d(DIAGNOSTICS, kind + " finish records=" + pipeline.records.size()
                + " promos=" + pipeline.updatedPromos.size() + " quotes=" + pipeline.liveQuotes.size()
                + " baseline=" + (pipeline.checkoutBaseline != null));
        if (!returnToApp) {
            hideOverlayPill();
            return;
        }
        message("比价完成，已回饭价簿展示结果");
        // Keep the Accessibility overlay visible during startActivity so HyperOS allows returning to MainActivity;
        // MainActivity.onResume() immediately calls LiveOrderImport.clearOverlayPill() once visible!
        returnToMainActivity();
    }

    private void harvestOrderTarget(OneTapPipeline pipeline, String recordText) {
        if (pipeline == null || recordText == null) return;
        String merchant = "";
        String dish = "";
        long baseFen = 0L;
        for (String line : recordText.split("\\n")) {
            if (merchant.isEmpty() && line.startsWith("商家：")) {
                merchant = StoreNavigation.name(line.substring(3));
            } else if (line.startsWith("菜名：")) {
                String body = line.substring(3).trim();
                int idx = body.indexOf(" 数量：");
                String cand = (idx > 0 ? body.substring(0, idx) : body).trim();
                if (!cand.isEmpty() && !cand.contains("我要分装") && !cand.contains("实付不满")
                        && !cand.contains("餐具") && !cand.contains("打包盒") && dish.isEmpty()) {
                    dish = cand;
                }
            } else if (baseFen == 0L && line.startsWith("订单实付：")) {
                try {
                    String num = line.substring(5).replaceAll("[^0-9.]", "");
                    if (!num.isEmpty()) {
                        baseFen = new java.math.BigDecimal(num).movePointRight(2).longValueExact();
                    }
                } catch (RuntimeException ignored) { }
            }
        }
        if (!merchant.isEmpty() && (pipeline.targetMerchant.isEmpty() || !pipeline.harvestedFreshTarget)) {
            pipeline.targetMerchant = merchant;
            // ALWAYS reset targetDish when switching to a freshly imported merchant so we never search a stale dish from another store!
            pipeline.targetDish = dish;
            if (baseFen > 0L) pipeline.targetBaseFen = baseFen;
            pipeline.harvestedFreshTarget = true;
        } else if (pipeline.targetDish.isEmpty() && !dish.isEmpty()
                && StoreNavigation.matches(pipeline.targetMerchant, merchant)) {
            pipeline.targetDish = dish;
        }
    }

    public static boolean isEnabled(Context context) {
        AccessibilityManager manager = context.getSystemService(AccessibilityManager.class);
        if (manager == null) return false;
        ComponentName expected = new ComponentName(context, LiveOrderImport.class);
        for (AccessibilityServiceInfo info : manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (expected.equals(ComponentName.unflattenFromString(info.getId()))) return true;
        }
        return false;
    }

    public static boolean canReadCurrentTaobaoImage() {
        return Build.VERSION.SDK_INT >= 34 && OfflineText.available();
    }

    public static boolean start(Context context, String packageName, int limit, boolean currentOrderOnly, boolean allowImageReading) {
        activePipeline = null;
        return connected != null && connected.startInternal(context, packageName, limit, currentOrderOnly, allowImageReading, false, !currentOrderOnly, true);
    }

    private boolean startInspectCheckoutInternal(Context context, String preferredPackage,
                                                 boolean fromForegroundActivity, boolean fromPipeline) {
        if (session != null) return false;
        Session run = new Session(Mode.INSPECT_CHECKOUT, preferredPackage == null ? "" : preferredPackage,
                1, true, canReadCurrentTaobaoImage());
        run.fromPipeline = fromPipeline;
        session = run;
        try {
            if (preferredPackage != null && !preferredPackage.isEmpty()) {
                launchAppReliably(context, preferredPackage, fromForegroundActivity);
            } else {
                message("请切回美团或淘宝闪购结算页，自动识别店名、菜品与价格");
            }
            Log.d(DIAGNOSTICS, "start inspect-checkout pkg=" + run.packageName);
            // Allow full transition animation settle (1.9s) so checkout OCR is razor-sharp with zero motion blur!
            schedule(preferredPackage != null && !preferredPackage.isEmpty() ? 1_900 : 1_100);
            return true;
        } catch (RuntimeException error) {
            session = null;
            return false;
        }
    }

    private boolean startInternal(Context context, String packageName, int limit, boolean currentOrderOnly,
                                  boolean allowImageReading, boolean fromPipeline, boolean needLaunch,
                                  boolean fromForegroundActivity) {
        if (session != null || !Set.of(TAOBAO, MEITUAN).contains(packageName)
                || limit < 1 || limit > 30) return false;
        boolean readImage = allowImageReading && TAOBAO.equals(packageName) && canReadCurrentTaobaoImage();
        if (needLaunch && context.getPackageManager().getLaunchIntentForPackage(packageName) == null) return false;
        Session next = new Session(Mode.IMPORT_ORDERS, packageName, limit, currentOrderOnly, readImage);
        next.fromPipeline = fromPipeline;
        session = next;
        try {
            if (needLaunch) launchAppReliably(context, packageName, fromForegroundActivity);
            Log.d(DIAGNOSTICS, "start " + next.platform + " limit=" + limit
                    + " current-only=" + currentOrderOnly + " window-ocr=" + readImage);
            schedule(950);
            return true;
        } catch (RuntimeException error) {
            session = null;
            return false;
        }
    }

    /** Launches Meituan or Taobao to search & claim a secret promo code (密令) and capture voucher value. */
    public static boolean startPromoClaim(Context context, PromoCodeCatalog.PromoEntry entry) {
        activePipeline = null;
        return connected != null && connected.startPromoClaimInternal(context, entry, "", 0L, false, true, true);
    }

    private boolean startPromoClaimInternal(Context context, PromoCodeCatalog.PromoEntry entry,
                                            String targetMerchant, long targetBaseFen,
                                            boolean fromPipeline, boolean needLaunch, boolean fromForegroundActivity) {
        if (session != null || entry == null || entry.code.isEmpty()) return false;
        String pkg = entry.targetPackage();
        if (needLaunch && context.getPackageManager().getLaunchIntentForPackage(pkg) == null) return false;
        copyClipboard(context, "饭价簿密令", entry.code);
        Session run = new Session(Mode.PROMO_CLAIM, pkg, 1, false, canReadCurrentTaobaoImage());
        run.fromPipeline = fromPipeline;
        run.promoEntry = entry;
        run.targetMerchant = targetMerchant == null ? "" : targetMerchant.trim();
        run.targetBaseFen = Math.max(0L, targetBaseFen);
        run.searchKeyword = entry.code;
        session = run;
        try {
            if (needLaunch) launchAppReliably(context, pkg, fromForegroundActivity);
            Log.d(DIAGNOSTICS, "start promo-claim " + run.platform + " code=" + entry.code
                    + " merchant=" + run.targetMerchant + " baseFen=" + run.targetBaseFen);
            schedule(1_050);
            return true;
        } catch (RuntimeException error) {
            session = null;
            return false;
        }
    }

    /**
     * "去下单" guided navigation: opens the winning platform (Meituan or Taobao Flash Sale),
     * navigates directly to the store + dish + checkout preview page, and STOPS cleanly for the user to pay themselves.
     */
    public static boolean startGoToOrder(Context context, String platformLabel, String merchant, String dishName) {
        activePipeline = null;
        if (connected == null || connected.session != null) return false;
        String pkg = OrderAnalysis.MEITUAN.equals(platformLabel) ? MEITUAN : TAOBAO;
        if (context.getPackageManager().getLaunchIntentForPackage(pkg) == null) return false;
        String keyword = LivePriceQuoteParser.searchKeywordForMerchant(merchant);
        if (keyword.isEmpty()) return false;
        if (!keyword.isEmpty()) copyClipboard(context, "饭价簿去下单", keyword);
        Session run = new Session(Mode.GO_TO_ORDER, pkg, 1, false, canReadCurrentTaobaoImage());
        run.targetMerchant = merchant == null ? "" : merchant.trim();
        run.targetDish = dishName == null ? "" : dishName.trim();
        run.searchKeyword = keyword;
        connected.session = run;
        try {
            connected.launchAppReliably(context, pkg, true);
            connected.showSwitchOverlayPill("饭价簿 · 正在带你前往" + (MEITUAN.equals(pkg) ? "美团" : "淘宝闪购") + "下单页…", connected.getPackageName());
            Log.d(DIAGNOSTICS, "start go-to-order " + run.platform + " merchant=" + run.targetMerchant + " dish=" + run.targetDish);
            connected.schedule(1_200);
            return true;
        } catch (RuntimeException error) {
            connected.session = null;
            return false;
        }
    }

    /** Launches Meituan or Taobao to recalculate live price for a merchant + dish (strictly read-only, never pays). */
    public static boolean startLiveReprice(Context context, String platformLabel, String merchant,
                                           String dishName, List<String> claimedPromoCodes) {
        activePipeline = null;
        return connected != null && connected.startLiveRepriceInternal(context, platformLabel, merchant, dishName, claimedPromoCodes, false, true, true);
    }

    private boolean startLiveRepriceInternal(Context context, String platformLabel, String merchant,
                                             String dishName, List<String> claimedPromoCodes,
                                             boolean fromPipeline, boolean needLaunch, boolean fromForegroundActivity) {
        if (session != null) return false;
        String pkg = OrderAnalysis.MEITUAN.equals(platformLabel) ? MEITUAN : TAOBAO;
        if (needLaunch && context.getPackageManager().getLaunchIntentForPackage(pkg) == null) return false;
        String keyword = LivePriceQuoteParser.searchKeywordForMerchant(merchant);
        if (keyword.isEmpty()) return false;
        if (!keyword.isEmpty()) copyClipboard(context, "饭价簿搜店", keyword);
        Session run = new Session(Mode.REPRICE_QUOTE, pkg, 1, false, canReadCurrentTaobaoImage());
        run.fromPipeline = fromPipeline;
        run.targetMerchant = merchant == null ? "" : merchant.trim();
        run.targetDish = dishName == null ? "" : dishName.trim();
        run.searchKeyword = keyword;
        run.claimedPromoCodes = claimedPromoCodes == null ? Collections.emptyList() : List.copyOf(claimedPromoCodes);
        if (fromPipeline && TAOBAO.equals(pkg) && activePipeline != null && activePipeline.enteredTaobaoStoreFromPromo) {
            activePipeline.enteredTaobaoStoreFromPromo = false;
            run.searchSubmitted = true;
            run.matchedCardTapped = true;
            Log.d(DIAGNOSTICS, "live-reprice taobao continuing directly from 188906 领取下单 into store " + run.targetMerchant);
        }
        session = run;
        try {
            if (needLaunch) launchAppReliably(context, pkg, fromForegroundActivity);
            Log.d(DIAGNOSTICS, "start live-reprice " + run.platform + " keyword=" + keyword);
            schedule(1_050);
            return true;
        } catch (RuntimeException error) {
            session = null;
            return false;
        }
    }

    private static void copyClipboard(Context context, String label, String text) {
        try {
            ClipboardManager cm = context.getSystemService(ClipboardManager.class);
            if (cm != null && text != null && !text.isEmpty()) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text));
            }
        } catch (RuntimeException ignored) { }
    }

    public static boolean isRunning() {
        return (connected != null && connected.session != null) || activePipeline != null;
    }

    public static Result takeResult() {
        Result result = pendingResult;
        pendingResult = null;
        return result;
    }

    public static void cancel() {
        if (connected != null && connected.session != null) {
            connected.session.cancelledByUser = true;
            connected.finish("已停止比价，已读内容已保留", false);
        } else if (connected != null && activePipeline != null) {
            connected.finishPipeline("已停止比价，已读内容已保留", false);
        }
    }

    @Override protected void onServiceConnected() {
        connected = this;
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            setServiceInfo(info);
        }
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        String evPkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
        if (TAOBAO.equals(evPkg) || MEITUAN.equals(evPkg)) {
            lastTargetPackage = evPkg;
        }
        Session run = session;
        if (run == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || !run.packageName.equals(evPkg)) return;
        String nextClass = event.getClassName() == null ? "" : event.getClassName().toString();
        if (nextClass.startsWith("com.") && nextClass.contains("Activity")) run.windowClass = nextClass;
    }

    @Override public void onInterrupt() { finish("系统中断了本次导入", false); }

    @Override public boolean onUnbind(Intent intent) {
        finish("订单导入授权已关闭", false);
        if (connected == this) connected = null;
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        hideOverlayPill();
        finish("导入服务已结束", false);
        visualWorker.shutdown();
        if (connected == this) connected = null;
        super.onDestroy();
    }

    private void schedule(long delay) {
        handler.removeCallbacks(checkScreen);
        if (session != null) handler.postDelayed(checkScreen, delay);
    }

    private void checkScreen() {
        Session run = session;
        if (run == null) return;
        long now = SystemClock.elapsedRealtime();
        if (Build.VERSION.SDK_INT >= 33 && (run.phase == Phase.PAGE || run.phase == Phase.READ_DETAIL
                || run.phase == Phase.OPEN_AMOUNTS || run.phase == Phase.READ_AMOUNTS || run.phase == Phase.READ_VISUAL)) {
            clearCache();
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        String activePkg = root == null || root.getPackageName() == null ? "" : root.getPackageName().toString();
        if (run.mode == Mode.INSPECT_CHECKOUT && run.packageName.isEmpty() && (TAOBAO.equals(activePkg) || MEITUAN.equals(activePkg))) {
            run.packageName = activePkg;
            run.platform = OrderPageRules.platform(activePkg);
        }
        boolean onTarget = root != null && !run.packageName.isEmpty() && run.packageName.equals(activePkg);
        if (now - run.started > 480_000) {
            finish("本次达到读取时间上限", onTarget);
            return;
        }
        if (!onTarget) {
            boolean systemConfirmDialog = "com.miui.securitycenter".equals(activePkg)
                    || "com.lbe.security.miui".equals(activePkg);
            if (systemConfirmDialog && !run.systemDialogNoted) {
                run.systemDialogNoted = true;
                Log.d(DIAGNOSTICS, "waiting for user approval on system dialog " + activePkg);
                showSwitchOverlayPill("饭价簿 · 请点系统弹窗「允许」以继续比价", getPackageName());
            }
            if (run.leftTargetAt == 0) run.leftTargetAt = now;
            long grace = systemConfirmDialog ? 45_000L
                    : (run.targetSeen ? 4_000 : (run.fromPipeline ? 18_000 : OPEN_TARGET_TIMEOUT));
            if (now - run.leftTargetAt > grace) finish("未继续停留在目标应用", false);
            else schedule(CHECK_INTERVAL);
            return;
        }
        pendingBouncePackage = "";
        run.systemDialogNoted = false;
        if (!run.fromPipeline) hideOverlayPill();
        run.targetSeen = true;
        run.leftTargetAt = 0;
        Screen screen = new Screen(root);
        if (run.mode == Mode.INSPECT_CHECKOUT) {
            handleInspectCheckout(run, screen, now);
            return;
        }
        if (run.mode == Mode.PROMO_CLAIM) {
            handlePromoClaim(run, screen, now);
            return;
        }
        if (run.mode == Mode.REPRICE_QUOTE || run.mode == Mode.GO_TO_ORDER) {
            handleRepriceQuote(run, screen, now);
            return;
        }
        switch (run.phase) {
            case FIND_LIST:
                findList(run, screen, now);
                break;
            case OPEN_DETAIL:
                waitForDetail(run, screen, now);
                break;
            case READ_DETAIL:
                readDetail(run, screen, now);
                break;
            case READ_VISUAL:
                if (screen.windowId != run.visualWindow || isList(run, screen)) {
                    if (run.currentOrderOnly) {
                        finish("订单页面已切换", true);
                    } else {
                        saveDetail(run);
                        if (isList(run, screen)) enter(run, Phase.FIND_LIST, now, 350);
                        else leaveDetail(run, now);
                    }
                } else {
                    requestVisualFrame(run, screen, now);
                }
                break;
            case OPEN_AMOUNTS:
                waitForAmounts(run, screen, now);
                break;
            case READ_AMOUNTS:
                readAmounts(run, screen, now);
                break;
            case RETURN_DETAIL:
                if (screen.windowId == run.detailWindow || isList(run, screen)) readDetail(run, screen, now);
                else if (now - run.phaseSince > 4_500) {
                    saveDetail(run);
                    finish("已保留明细，返回后未识别到原订单", true);
                } else schedule(CHECK_INTERVAL);
                break;
            case RETURN_LIST:
                if (isList(run, screen)) enter(run, Phase.FIND_LIST, now, 350);
                else if (now - run.phaseSince > 6_000) finish("返回后未识别到订单列表", true);
                else schedule(CHECK_INTERVAL);
                break;
            case PAGE:
                if (isList(run, screen)) {
                    boolean moved = !run.lastListView.equals(screen.listFingerprint(run.platform));
                    if (moved || now - run.phaseSince >= 2_300) enter(run, Phase.FIND_LIST, now, 250);
                    else schedule(CHECK_INTERVAL);
                }
                else if (now - run.phaseSince > 5_000) finish("翻动后未识别到订单列表", true);
                else schedule(CHECK_INTERVAL);
                break;
        }
    }

    private boolean isList(Session run, Screen screen) {
        if (TAOBAO.equals(run.packageName) && run.flashOrderTaps > 0
                && TaobaoOrderNavigation.orderPage(screen.labels)
                && !screen.labels.contains("确认收货") && !screen.labels.contains("已发货")
                && screen.labels.stream().noneMatch(t -> t.contains("闪购") && t.contains("未选中"))
                && screen.labels.stream().anyMatch(TaobaoOrderNavigation::flash)
                && screen.labels.stream().anyMatch(OrderPageRules::isTaobaoRowStatus)
                && screen.labels.stream().anyMatch(t -> t.contains("¥") || t.contains("￥"))) {
            run.listWindow = screen.windowId;
            return true;
        }
        if (OrderPageRules.isList(run.platform, screen.labels, run.windowClass)) {
            run.listWindow = screen.windowId;
            return true;
        }
        return run.platform.equals("meituan") && run.listWindow == screen.windowId
                && !OrderPageRules.isDetail(run.platform, screen.labels, run.windowClass)
                && OrderPageRules.isMeituanListContinuation(screen.labels);
    }

    private boolean isDetail(Session run, Screen screen) {
        return OrderPageRules.isDetail(run.platform, screen.labels, run.windowClass);
    }

    private void findList(Session run, Screen screen, long now) {
        if (run.currentOrderOnly) {
            boolean knownDetail = isDetail(run, screen);
            if (run.allowImageReading && (knownDetail || screen.labels.size() <= 12 || run.windowClass.endsWith(".TMSActivity"))
                    && !isList(run, screen) && now - run.phaseSince <= OPEN_TARGET_TIMEOUT) {
                requestVisualFrame(run, screen, now);
            } else if (knownDetail) {
                run.attempted = 1;
                run.detailWindow = screen.windowId;
                enter(run, Phase.READ_DETAIL, now, 300);
            } else {
                if (!run.prompted) {
                    run.prompted = true;
                    message("请打开要导入的订单详情。");
                }
                if (now - run.phaseSince > OPEN_TARGET_TIMEOUT) finish("未识别到当前订单详情", true);
                else schedule(CHECK_INTERVAL);
            }
            return;
        }
        if (!isList(run, screen)) {
            if (TAOBAO.equals(run.packageName) && navigateTaobaoOrders(run, screen, now)) return;
            if (run.triedAnchors.isEmpty() && (isDetail(run, screen) || OrderPageRules.isCheckoutPreviewScreen(screen.labels))
                    && run.backToHomeAttempts++ < 3) {
                run.windowClass = "";
                performGlobalAction(GLOBAL_ACTION_BACK);
                schedule(1_050);
                return;
            }
            String[] entries = run.platform.equals("meituan")
                    ? new String[]{"全部订单", "我的订单", "订单", "我的"}
                    : taobaoEntries(screen);
            for (String entry : entries) {
                if (!OrderPageRules.isOrderTab(run.platform, entry) || run.navigation.contains(entry)) continue;
                Label target = screen.uniqueNav(entry);
                if (target == null) continue;
                run.navigation.add(entry);
                Log.d(DIAGNOSTICS, run.platform + " order-nav tapped " + entry);
                if (tap(target)) { schedule(1_450); return; }
            }
            // On Meituan Main Home, if bottom "我的" tab wasn't exposed in accessibility nodes, tap bottom-right directly instead of pressing Back out of Meituan!
            boolean onMeituanHome = run.platform.equals("meituan")
                    && (run.windowClass.endsWith(".homepage.activity.MainActivity")
                        || screen.labels.stream().anyMatch(s -> s.contains("搜索框，点击可搜索")));
            if (onMeituanHome && run.navigation.add("我的") && screen.viewport.width() > 200) {
                Path p = new Path();
                p.moveTo(screen.viewport.left + screen.viewport.width() * 0.90f,
                        screen.viewport.top + screen.viewport.height() * 0.955f);
                Log.d(DIAGNOSTICS, "meituan order-nav tapped bottom-right 我的 tab");
                if (dispatch(p, 70)) { schedule(1_450); return; }
            }
            // If stuck inside a nested subpage (store/search/188906/11525) where neither order list nor home tabs appear, step Back!
            boolean hasAnyHomeOrOrderCue = onMeituanHome
                    || screen.labels.contains("我的") || screen.labels.contains("我的淘宝")
                    || screen.labels.contains("全部订单") || screen.labels.contains("我的订单")
                    || screen.labels.contains("查看全部订单") || screen.labels.contains("推荐")
                    || (TAOBAO.equals(run.packageName) && TaobaoOrderNavigation.orderPage(screen.labels));
            if (run.triedAnchors.isEmpty() && !hasAnyHomeOrOrderCue && run.backToHomeAttempts++ < 10) {
                run.windowClass = "";
                performGlobalAction(GLOBAL_ACTION_BACK);
                Log.d(DIAGNOSTICS, run.platform + " stepping back to locate order tab attempt=" + run.backToHomeAttempts);
                schedule(1_050);
                return;
            }
            if (!run.prompted) {
                run.prompted = true;
                message(run.platform.equals("meituan") ? "请打开美团「我的 → 全部订单」" : "请打开「我的淘宝 → 待收货 → 闪购」");
            }
            long waitLimit = run.fromPipeline ? 20_000L : 90_000L;
            if (now - run.phaseSince > waitLimit) finish("未在目标平台识别到外卖订单列表", true);
            else schedule(CHECK_INTERVAL);
            return;
        }
        if (run.records.size() >= run.limit || run.attempted >= run.limit) {
            finish(run.records.size() >= run.limit ? "已达到本次导入上限" : "已检查本次选定范围", true);
            return;
        }

        List<Label> anchors = new ArrayList<>();
        for (Label label : screen.nodes) {
            if (screen.containsAnchor(label) && OrderPageRules.isListAnchor(run.platform, label.text)) anchors.add(label);
        }
        for (int i = 0; i < anchors.size(); i++) {
            Label anchor = anchors.get(i);
            List<String> row = run.platform.equals("taobao") ? screen.orderRow(anchors, i) : List.of();
            String key = run.platform.equals("meituan") ? digest(anchor.text) : row.size() < 3 ? "" : digest(String.join("\n", row));
            if (key.isEmpty() || !run.triedAnchors.add(key)) continue;
            run.attempted++;
            run.unchangedListMoves = 0;
            run.anchorTime = run.platform.equals("meituan") ? anchor.text : "";
            run.listFields = row;
            run.detail.clear();
            run.detailPages.clear();
            run.receiptLines.clear();
            run.orderDishImages.clear();
            run.detailMoves = 0;
            run.amountsWindow = -1;
            run.amountsMoves = 0;
            run.amountsOpened = false;
            run.amountsAttempted = false;
            run.meituanThumbAttempted = false;
            run.meituanOcrAttempts = 0;
            run.visualWindow = -1;
            run.visualStartAttempts = 0;
            run.visualPriceScansRemaining = 0;
            run.visualBreakdownBefore = Set.of();
            run.windowClass = "";
            if (tap(anchor)) enter(run, Phase.OPEN_DETAIL, now, 1_250);
            else schedule(CHECK_INTERVAL);
            return;
        }
        String view = screen.listFingerprint(run.platform);
        if (!view.equals(run.lastListView)) run.unchangedListMoves = 0;
        if (run.unchangedListMoves >= MAX_SCROLL_ATTEMPTS_PER_VIEW || run.pageMoves >= run.limit + 4) {
            finish("继续滚动后未找到新的可识别订单", true);
            return;
        }
        run.lastListView = view;
        int attempt = run.unchangedListMoves++;
        run.pageMoves++;
        boolean requested = attempt == 1 && screen.scrollListForward(anchors);
        if (!requested) requested = scrollList(screen, attempt);
        Log.d(DIAGNOSTICS, run.platform + " list-scroll=" + run.pageMoves + " attempt-in-view=" + (attempt + 1)
                + " visible-anchors=" + anchors.size() + " requested=" + requested);
        enter(run, Phase.PAGE, now, 1_250);
    }

    private boolean navigateTaobaoOrders(Session run, Screen screen, long now) {
        if (run.visualPending) { schedule(CHECK_INTERVAL); return true; }
        boolean orders = TaobaoOrderNavigation.orderPage(screen.labels);
        boolean profile = TaobaoOrderNavigation.profile(screen.labels);
        if (orders && screen.labels.stream().anyMatch(TaobaoOrderNavigation::selected)) return false;
        if (now - run.phaseSince > 18_000 || !run.triedAnchors.isEmpty()) return false;
        if (now - run.orderTapAt < 1650) { schedule(450); return true; }
        List<ReceiptRows.Label> rows = screen.positioned();
        ReceiptRows.Label entry = TaobaoOrderNavigation.next(rows, screen.labels,
                screen.viewport.width(), screen.viewport.height(), run.flashOrderTaps > 0);
        if (entry != null && canOpenOrderTab(run, orders)) {
            Label node = screen.nodes.get(rows.indexOf(entry));
            if (screen.containsNavTarget(node) && tap(node)) {
                recordOrderTab(run, orders);
                return true;
            }
        }
        // Some versions expose only a grouped WebView. Never use the badge on an order card.
        if (!run.allowImageReading || run.orderScans >= 4 || (!profile && !orders
                && screen.labels.size() > 12 && !screen.labels.contains("我的订单"))) return false;
        run.orderScans++;
        run.visualPending = true;
        OrderWindowOcr.capture(this, screen.windowId, visualWorker, frame -> {
            if (session != run) return;
            run.visualPending = false;
            List<String> lines = new ArrayList<>(screen.labels);
            for (ReceiptRows.Label row : frame.rows) lines.add(row.text);
            boolean onOrders = TaobaoOrderNavigation.orderPage(lines);
            ReceiptRows.Label target = TaobaoOrderNavigation.next(frame.rows, lines, frame.width, frame.height,
                    run.flashOrderTaps > 0);
            Rect bounds = activeWindowBounds(screen.windowId);
            if (target != null && canOpenOrderTab(run, onOrders) && !bounds.isEmpty()
                    && tapFrameCenter(bounds, frame, target)) recordOrderTab(run, onOrders);
            else schedule(600);
        }, ignored -> {
            if (session == run) { run.visualPending = false; schedule(600); }
        });
        return true;
    }

    private static boolean canOpenOrderTab(Session run, boolean orders) {
        return orders ? run.flashOrderTaps < 2 : run.receivingTaps < 2 && run.flashOrderTaps == 0;
    }

    private void recordOrderTab(Session run, boolean orders) {
        if (orders) run.flashOrderTaps++;
        else run.receivingTaps++;
        run.orderScans = 0;
        run.orderTapAt = SystemClock.elapsedRealtime();
        schedule(1_800);
    }

    private String[] taobaoEntries(Screen screen) {
        if (TaobaoOrderNavigation.orderPage(screen.labels) || screen.labels.contains("全部订单")
                && !screen.labels.contains("我的淘宝")) return new String[0];
        if (TaobaoOrderNavigation.profile(screen.labels)) return new String[]{"查看全部订单", "全部订单", "我的订单"};
        return new String[]{"我的淘宝", "查看全部订单", "全部订单", "我的订单", "订单"};
    }

    private void waitForDetail(Session run, Screen screen, long now) {
        if (run.platform.equals("taobao") && run.allowImageReading && !isList(run, screen)
                && (isDetail(run, screen) || screen.labels.size() <= 16
                    || run.windowClass.endsWith(".TMSActivity") || now - run.phaseSince >= 1_500)) {
            requestVisualFrame(run, screen, now);
            return;
        }
        if (isDetail(run, screen)) {
            run.detailWindow = screen.windowId;
            enter(run, Phase.READ_DETAIL, now, 300);
        } else if (now - run.phaseSince > 4_600) {
            if (isList(run, screen)) {
                saveListSummary(run);
                enter(run, Phase.FIND_LIST, now, 350);
            } else {
                // A list tap may open a non-food order or a shop. Only return once, without reading that page.
                saveListSummary(run);
                leaveDetail(run, now);
            }
        } else schedule(CHECK_INTERVAL);
    }

    private void readDetail(Session run, Screen screen, long now) {
        if (isList(run, screen)) {
            saveDetail(run);
            if (run.currentOrderOnly) finish("已查看当前订单", true);
            else enter(run, Phase.FIND_LIST, now, 350);
            return;
        }
        // A once-verified detail remains the same window when its title scrolls off-screen.
        if (screen.windowId != run.detailWindow) {
            finish("订单详情窗口发生变化，已停止", true);
            return;
        }
        if (run.visualPending) {
            schedule(CHECK_INTERVAL);
            return;
        }
        captureDetail(run, screen);
        // Synchronously capture Meituan OCR across top/scrolled frames until first dish thumbnail, merchant & dish are found!
        boolean needMeituanThumb = run.orderDishImages.isEmpty();
        boolean needMeituanMerchant = !hasCapturedMerchant(run);
        boolean needMeituanDish = !hasCapturedDish(run);
        if (run.platform.equals("meituan") && canReadCurrentTaobaoImage()
                && (needMeituanThumb || needMeituanMerchant || needMeituanDish) && run.meituanOcrAttempts < 4
                && run.detailMoves <= 3 && run.meituanOcrAttempts <= run.detailMoves) {
            run.meituanOcrAttempts++;
            run.visualPending = true;
            captureMeituanDetailOcr(run, screen.windowId);
            return;
        }
        if (!run.amountsAttempted) {
            // An explicitly expanded control is already displaying its amounts.
            if (screen.amountsAlreadyExpanded()) {
                run.amountsAttempted = true;
                recordAmountsOpened(run);
            } else {
                Label priceDetails = screen.priceDetails();
                if (priceDetails != null) {
                    run.amountsAttempted = true;
                    if (expand(priceDetails)) {
                        run.amountsBeforeTap = screen.fingerprint();
                        Log.d(DIAGNOSTICS, run.platform + " price-details requested at record=" + run.attempted);
                        enter(run, Phase.OPEN_AMOUNTS, now, 850);
                        return;
                    }
                }
            }
        }
        if (run.detailMoves < 2) {
            for (Label label : screen.nodes) {
                if (OrderPageRules.isDetailExpand(label.text) && run.expanded.add(label.text) && tap(label)) {
                    schedule(900);
                    return;
                }
            }
        }
        if (run.detailMoves++ < MAX_DETAIL_SCROLLS && scrollDetail(screen)) {
            schedule(900);
            return;
        }
        saveDetail(run);
        if (run.currentOrderOnly) finish("已查看当前订单", true);
        else leaveDetail(run, now);
    }

    private void waitForAmounts(Session run, Screen active, long now) {
        Screen amounts = amountsPanel(run, active);
        if (amounts != null && amounts.windowId != run.detailWindow) {
            run.amountsWindow = amounts.windowId;
            recordAmountsOpened(run);
            captureDetail(run, amounts);
            enter(run, Phase.READ_AMOUNTS, now, 500);
            return;
        }
        if (active.windowId == run.detailWindow && !active.fingerprint().equals(run.amountsBeforeTap)
                && (amounts != null || active.amountsAlreadyExpanded())) {
            recordAmountsOpened(run);
            enter(run, Phase.READ_DETAIL, now, 350);
            return;
        }
        if (now - run.phaseSince < PRICE_PANEL_TIMEOUT) {
            schedule(CHECK_INTERVAL);
            return;
        }
        if (active.windowId == run.detailWindow) enter(run, Phase.READ_DETAIL, now, 350);
        else if (isList(run, active)) readDetail(run, active, now);
        else if (performGlobalAction(GLOBAL_ACTION_BACK)) enter(run, Phase.RETURN_DETAIL, now, 850);
        else {
            saveDetail(run);
            finish("已保留可见订单内容，明细窗口无法关闭", true);
        }
    }

    private void requestVisualFrame(Session run, Screen screen, long now) {
        if (run.visualPending) { schedule(CHECK_INTERVAL); return; }
        if (run.phase != Phase.READ_VISUAL) {
            if (screen.windowId != run.visualWindow) {
                run.visualWindow = screen.windowId;
                run.visualStartAttempts = 0;
            }
            if (run.visualStartAttempts >= MAX_VISUAL_START_ATTEMPTS || now - run.phaseSince > OPEN_TARGET_TIMEOUT) {
                if (run.currentOrderOnly) {
                    finish("未能确认这是淘宝闪购订单，请从已送达订单的详情顶部开始", true);
                } else {
                    saveListSummary(run);
                    leaveDetail(run, now);
                }
                return;
            }
        }
        Rect bounds = new Rect();
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getId() == screen.windowId && window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                    && (window.isActive() || window.isFocused())) window.getBoundsInScreen(bounds);
        }
        if (bounds.width() < 150 || bounds.height() < 300) {
            if (now - run.phaseSince >= OPEN_TARGET_TIMEOUT) finish("无法读取当前订单窗口", true);
            else schedule(CHECK_INTERVAL);
            return;
        }
        run.visualStartAttempts++;
        run.visualPending = true;
        int requestedWindow = screen.windowId;
        try {
            OrderWindowOcr.capture(this, requestedWindow, visualWorker,
                    frame -> acceptVisualFrame(run, requestedWindow, bounds, frame),
                    errorCode -> visualCaptureFailed(run, errorCode));
            schedule(CHECK_INTERVAL);
        } catch (RuntimeException error) {
            visualCaptureFailed(run, ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS);
        }
    }

    private boolean hasCapturedMerchant(Session run) {
        for (String line : run.receiptLines) {
            if (line.startsWith("商家名称：") || line.startsWith("商家：")) return true;
        }
        return false;
    }

    private boolean hasCapturedDish(Session run) {
        for (String line : run.receiptLines) {
            if (line.startsWith("菜名：") || line.startsWith("菜名:")) return true;
        }
        return false;
    }

    private void captureMeituanDetailOcr(Session run, int windowId) {
        try {
            OrderWindowOcr.capture(this, windowId, visualWorker,
                    frame -> {
                        if (session != run) return;
                        run.visualPending = false;
                        if (frame != null) {
                            // Preserve top-to-bottom insertion order so the VERY FIRST dish photo becomes the order icon!
                            for (Map.Entry<String, String> entry : frame.dishImages.entrySet()) {
                                run.orderDishImages.putIfAbsent(entry.getKey(), entry.getValue());
                            }
                            List<String> enriched = ReceiptRows.enrich(frame.rows, frame.width);
                            run.receiptLines.addAll(enriched);
                            ReceiptRows.CheckoutSnapshot snap = ReceiptRows.extractCheckoutHeaderAndDish(frame.rows, frame.width);
                            if (!hasCapturedMerchant(run) && !snap.merchant.isEmpty()) {
                                run.receiptLines.add("商家名称：" + snap.merchant);
                            }
                            if (!hasCapturedDish(run)) {
                                String fallbackDish = !snap.dishName.isEmpty() ? snap.dishName
                                        : (run.orderDishImages.isEmpty() ? "" : run.orderDishImages.keySet().iterator().next());
                                if (!fallbackDish.isEmpty()) {
                                    run.receiptLines.add("菜名：" + fallbackDish + " 数量：1");
                                }
                            }
                            Log.d(DIAGNOSTICS, "meituan detail-ocr move=" + run.detailMoves
                                    + " thumbs=" + run.orderDishImages.size()
                                    + " hasMerchant=" + hasCapturedMerchant(run)
                                    + " hasDish=" + hasCapturedDish(run));
                        }
                        schedule(250);
                    },
                    ignored -> {
                        if (session != run) return;
                        run.visualPending = false;
                        schedule(350);
                    });
        } catch (RuntimeException ignored) {
            run.visualPending = false;
            schedule(350);
        }
    }

    private void acceptVisualFrame(Session run, int windowId, Rect bounds, OrderWindowOcr.Frame frame) {
        if (session != run) return;
        run.visualPending = false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getWindowId() != windowId || !run.packageName.equals(String.valueOf(root.getPackageName()))) {
            if (run.currentOrderOnly) finish("订单页面已切换", false);
            else { saveDetail(run); leaveDetail(run, SystemClock.elapsedRealtime()); }
            return;
        }
        for (Map.Entry<String, String> entry : frame.dishImages.entrySet()) {
            run.orderDishImages.putIfAbsent(entry.getKey(), entry.getValue());
        }
        List<String> text = new ArrayList<>();
        for (ReceiptRows.Label row : frame.rows) {
            String compact = row.text.replace(" ", "");
            if (compact.startsWith("送至")) text.add("送至");
            else if (!compact.matches(".*(?:收货地址|配送地址|联系电话|联系号码|手机号).*")) text.add(row.text);
        }
        boolean looksLikeReceipt = OrderPageRules.isVisualTaobaoReceipt(text);
        if (run.phase != Phase.READ_VISUAL) {
            boolean recognizedOrder = OrderPageRules.isVisualTaobaoReceiptStart(text)
                    || (looksLikeReceipt && OrderPageRules.isDetail(TAOBAO, new Screen(root).labels, run.windowClass));
            Log.d(DIAGNOSTICS, "taobao window-ocr frame=" + frame.width + "x" + frame.height + " lines=" + text.size()
                    + " completed=" + OrderPageRules.hasVisualCompletedStatus(text) + " receipt-shape=" + looksLikeReceipt
                    + " start-confirmed=" + recognizedOrder);
            if (!recognizedOrder && run.visualStartAttempts == 1) Log.d(DIAGNOSTICS,
                    "taobao window-ocr receipt cues=" + OrderPageRules.visualReceiptCues(text));
            if (!recognizedOrder) {
                schedule(1_450);
                return;
            }
            if (run.currentOrderOnly) run.attempted = 1;
            run.phase = Phase.READ_VISUAL;
            run.phaseSince = SystemClock.elapsedRealtime();
            Log.d(DIAGNOSTICS, "taobao window-ocr confirmed receipt");
        }
        List<String> items = ReceiptRows.enrich(frame.rows, frame.width);
        ReceiptRows.Label priceHeading = findVisualPriceHeading(frame);
        Set<String> breakdown = OrderPageRules.visualBreakdownEntries(text);
        Log.d(DIAGNOSTICS, "taobao receipt scan=" + run.detailMoves + " receipt-shape=" + looksLikeReceipt
                + " cues=" + OrderPageRules.visualReceiptCues(text) + " positioned-fields=" + items.size()
                + " candidate=" + (priceHeading != null) + " breakdown=" + breakdown
                + " thumbs=" + run.orderDishImages.size());
        String pageKey = digest(String.join("\n", text));
        boolean newPage = run.detailPages.add(pageKey);
        if (newPage) {
            if (!run.detail.isEmpty()) run.detail.add("订单详情");
            run.detail.addAll(text);
            run.receiptLines.addAll(items);
            if (!hasCapturedMerchant(run)) {
                ReceiptRows.CheckoutSnapshot snap = ReceiptRows.extractCheckoutHeaderAndDish(frame.rows, frame.width);
                if (!snap.merchant.isEmpty()) run.receiptLines.add("商家名称：" + snap.merchant);
            }
            if (priceHeading != null) {
                Set<String> totals = new HashSet<>();
                for (ReceiptRows.Label label : frame.rows) {
                    if (label != priceHeading && (label.left < frame.width * .57 || !sameVisualLine(label, priceHeading))) continue;
                    String paid = OrderPageRules.taobaoSummaryPaid(label.text);
                    if (!paid.isEmpty()) totals.add(paid);
                }
                if (totals.size() == 1) run.receiptLines.add("订单实付：" + totals.iterator().next());
            }
        }
        boolean itemAndFees = items.stream().anyMatch(line -> line.startsWith("菜名："))
                && breakdown.stream().anyMatch(entry -> Set.of("配送费", "打包费", "包装费", "餐盒费", "商品小计").contains(entry));
        if ((priceHeading != null && isVisualPriceHeadingExpanded(frame, priceHeading))
                || (priceHeading != null && itemAndFees)
                || (run.visualPriceScansRemaining > 1 && newPage
                        && breakdown.stream().anyMatch(entry -> !run.visualBreakdownBefore.contains(entry)))) {
            recordAmountsOpened(run);
        }
        if ((looksLikeReceipt || OrderPageRules.hasVisualPriceDetailsContext(text))
                && !run.amountsOpened && !run.amountsAttempted && priceHeading != null
                && tapVisualPriceDetails(frame, bounds, priceHeading)) {
            run.amountsAttempted = true;
            run.visualBreakdownBefore = breakdown;
            run.visualPriceScansRemaining = 3;
            Log.d(DIAGNOSTICS, "taobao window-ocr requested price details");
            schedule(1_450);
            return;
        }
        if (!run.amountsOpened && run.visualPriceScansRemaining > 0) {
            run.visualPriceScansRemaining--;
            if (run.visualPriceScansRemaining == 1 && scrollDetail(bounds, .45f, .58f)) run.detailMoves++;
            schedule(1_150);
            return;
        }
        if (newPage && run.detailMoves < MAX_VISUAL_SCROLLS && scrollDetail(bounds, .83f, .50f)) {
            run.detailMoves++;
            schedule(1_200);
            return;
        }
        if (run.currentOrderOnly) {
            finish(run.amountsOpened ? "已识别淘宝订单及展开的价格明细" : "已识别订单画面，价格明细展开状态待核对", true);
        } else {
            saveDetail(run);
            leaveDetail(run, SystemClock.elapsedRealtime());
        }
    }

    private ReceiptRows.Label findVisualPriceHeading(OrderWindowOcr.Frame frame) {
        ReceiptRows.Label heading = null;
        for (ReceiptRows.Label label : frame.rows) {
            if (label.left < 0 || label.left > frame.width * .37 || label.top < frame.height * .12
                    || label.bottom > frame.height * .96) continue;
            boolean knownHeading = OrderPageRules.isVisualPriceDetails(label.text)
                    || OrderPageRules.isVisualPriceDetailsExpanded(label.text);
            if (!knownHeading && !(OrderPageRules.isTaobaoSummaryHeading(label.text)
                    && (OrderPageRules.hasTaobaoSummaryPaid(label.text) || frame.rows.stream().anyMatch(paid ->
                        paid.left > frame.width * .57 && sameVisualLine(paid, label)
                            && OrderPageRules.hasTaobaoSummaryPaid(paid.text))))) continue;
            if (heading != null && !sameVisualLine(label, heading)) return null;
            heading = label;
        }
        return heading;
    }

    private boolean isVisualPriceHeadingExpanded(OrderWindowOcr.Frame frame, ReceiptRows.Label heading) {
        return OrderPageRules.isVisualPriceDetailsExpanded(heading.text) || frame.rows.stream().anyMatch(arrow ->
                arrow.left >= heading.right - frame.width * .015 && arrow.left <= heading.right + frame.width * .08
                        && sameVisualLine(arrow, heading) && OrderPageRules.isVisualExpandedChevron(arrow.text));
    }

    private static boolean sameVisualLine(ReceiptRows.Label first, ReceiptRows.Label second) {
        return Math.min(first.bottom, second.bottom) > Math.max(first.top, second.top);
    }

    private boolean tapVisualPriceDetails(OrderWindowOcr.Frame frame, Rect bounds, ReceiptRows.Label heading) {
        float x = heading.left + Math.min((heading.right - heading.left) / 2f, (heading.bottom - heading.top) * 1.8f);
        float y = (heading.top + heading.bottom) / 2f;
        Path path = new Path();
        path.moveTo(bounds.left + x * bounds.width() / frame.width, bounds.top + y * bounds.height() / frame.height);
        return dispatch(path, 70);
    }

    private void visualCaptureFailed(Session run, int errorCode) {
        if (session != run) return;
        run.visualPending = false;
        Log.d(DIAGNOSTICS, "taobao window-ocr failed code=" + errorCode);
        if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) { schedule(1_450); return; }
        String reason = errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ? "系统禁止读取这个订单窗口的画面"
                : errorCode == ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ? "无障碍服务的画面读取能力未生效"
                : "当前订单的画面识别未完成";
        finish(reason, false);
    }

    private Screen amountsPanel(Session run, Screen active) {
        boolean activeHasAmounts = OrderPageRules.isVerifiedAmountsPanel(active.labels)
                || (run.platform.equals("meituan") && OrderPageRules.hasReceiptChargeFields(active.labels)
                        && !active.fingerprint().equals(run.amountsBeforeTap))
                || (active.windowId == run.detailWindow && active.priceDetails() == null && !active.fingerprint().equals(run.amountsBeforeTap)
                        && active.receiptFields().stream().anyMatch(line -> !run.receiptLines.contains(line)));
        if (activeHasAmounts && active.windowId != run.detailWindow) return active;
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || window.getId() == active.windowId
                    || (!window.isActive() && !window.isFocused())) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || !run.packageName.equals(String.valueOf(root.getPackageName()))) continue;
            Screen candidate = new Screen(root);
            if (candidate.windowId == run.amountsWindow || OrderPageRules.isVerifiedAmountsPanel(candidate.labels)) return candidate;
        }
        return activeHasAmounts ? active : null;
    }

    private void readAmounts(Session run, Screen active, long now) {
        Screen amounts = active.windowId == run.amountsWindow ? active : amountsPanel(run, active);
        if (amounts == null || amounts.windowId != run.amountsWindow) {
            if (active.windowId == run.detailWindow || isList(run, active)) enter(run, Phase.READ_DETAIL, now, 350);
            else {
                saveDetail(run);
                finish("已保留明细，明细窗口发生变化", true);
            }
            return;
        }
        boolean changed = captureDetail(run, amounts);
        if ((changed || run.amountsMoves == 0) && run.amountsMoves++ < 4 && scrollDetail(amounts)) {
            schedule(850);
            return;
        }
        if (performGlobalAction(GLOBAL_ACTION_BACK)) enter(run, Phase.RETURN_DETAIL, now, 850);
        else {
            saveDetail(run);
            finish("已保留明细，明细窗口无法关闭", true);
        }
    }

    private boolean captureDetail(Session run, Screen screen) {
        if (!run.detailPages.add(screen.fingerprint())) return false;
        if (!run.detail.isEmpty()) run.detail.add("订单详情");
        run.detail.addAll(screen.labels);
        run.receiptLines.addAll(screen.receiptFields());
        return true;
    }

    private void recordAmountsOpened(Session run) {
        if (run.amountsOpened) return;
        run.amountsOpened = true;
        run.ordersWithAmounts++;
        Log.d(DIAGNOSTICS, run.platform + " price-details opened at record=" + run.attempted);
    }

    private boolean expand(Label label) {
        if (label.node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND)
                && label.node.performAction(AccessibilityNodeInfo.ACTION_EXPAND)) return true;
        if (label.node.isClickable() && label.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        return tap(label);
    }

    private void handleInspectCheckout(Session run, Screen screen, long now) {
        if (now - run.started > 38_000L) {
            if (run.inspectedBaseline != null) {
                finishInspectCheckout(run, "已识别当前结算页：" + run.inspectedBaseline.merchant + " · " + run.inspectedBaseline.dishName, true);
            } else {
                List<String> missing = new ArrayList<>();
                if (StoreNavigation.keyword(run.inspectMerchant).isEmpty()) missing.add("店名");
                if (run.inspectDish.isEmpty()) missing.add("菜品");
                if (!run.inspectHasTotal) missing.add("应付总价");
                finishInspectCheckout(run, (missing.isEmpty() ? "结算页信息未能匹配" : "结算页未识别到" + String.join("、", missing))
                        + "，请让店名、菜品与应付总价同时可见后重试", false);
            }
            return;
        }
        collectSanitizedScreenLines(run, screen.labels);
        String platformLabel = run.platform.equals("meituan") ? OrderAnalysis.MEITUAN : OrderAnalysis.TAOBAO_ELEME;
        if (run.visualPending) {
            schedule(CHECK_INTERVAL);
            return;
        }
        // 2-frame OCR on checkout screen: Frame 1 captures merchant/dish/thumbnail/totals,
        // then 1 gentle middle scroll captures bottom 超级吃货卡(¥2.9) / 美团神券包 so real net savings are audited!
        if (run.allowImageReading && run.inspectOcrAttempts < 4) {
            run.inspectOcrAttempts++;
            run.visualPending = true;
            OrderWindowOcr.capture(this, screen.windowId, visualWorker, frame -> {
                if (session != run) return;
                run.visualPending = false;
                for (Map.Entry<String, String> entry : frame.dishImages.entrySet()) {
            run.orderDishImages.putIfAbsent(entry.getKey(), entry.getValue());
        }
                List<String> ocrLines = new ArrayList<>();
                for (ReceiptRows.Label row : frame.rows) ocrLines.add(row.text);
                collectSanitizedScreenLines(run, ocrLines);
                // Keep Frame 1's top-of-checkout lines when reading Frame 2 after scrolling down!
                if (!run.inspectCardScrolled) {
                    run.checkoutMergedLines.clear();
                    run.checkoutMergedLines.addAll(screen.labels);
                }
                run.checkoutMergedLines.addAll(ocrLines);
                run.checkoutMergedFields.addAll(ReceiptRows.enrich(frame.rows, frame.width));

                ReceiptRows.CheckoutSnapshot snap = ReceiptRows.checkoutFromSources(
                        frame.rows, frame.width, screen.positioned(), screen.viewport.width());
                if (snap != null) {
                    String nextMerchant = refineFromAccessibilityLabels(snap.merchant, screen.labels, true);
                    String nextDish = refineFromAccessibilityLabels(snap.dishName, screen.labels, false);
                    if (!StoreNavigation.keyword(nextMerchant).isEmpty()) run.inspectMerchant = nextMerchant;
                    if (!nextDish.isEmpty()) run.inspectDish = nextDish;
                } else if (!run.inspectCardScrolled || run.inspectedBaseline == null) {
                    schedule(1_200);
                    return;
                }
                String img = run.orderDishImages.isEmpty() ? "" : run.orderDishImages.values().iterator().next();
                LivePriceQuoteParser.PlatformQuote parsed = LivePriceQuoteParser.parseScreen(
                        platformLabel, run.inspectMerchant, run.inspectDish,
                        new ArrayList<>(run.checkoutMergedLines),
                        new ArrayList<>(run.checkoutMergedFields),
                        Collections.emptyList(), img, System.currentTimeMillis());
                boolean parsedFinal = parsed != null && parsed.kind == LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL
                        && parsed.finalTotalFen != null;
                run.inspectHasTotal |= parsedFinal;
                if (parsedFinal && !StoreNavigation.keyword(run.inspectMerchant).isEmpty() && !run.inspectDish.isEmpty()) {
                    run.inspectedBaseline = new CheckoutBaseline(
                            platformLabel,
                            run.inspectMerchant, run.inspectDish,
                            img, parsed.finalTotalFen, System.currentTimeMillis());
                    run.bestQuote = parsed;
                }
                if (run.inspectedBaseline != null) {
                    // Gently scroll down ONCE in the safe middle zone (away from bottom 立即支付!) to read 吃货卡 ¥2.9 / 神券包 price
                    if (!run.inspectCardScrolled) {
                        run.inspectCardScrolled = true;
                        Rect wBounds = activeWindowBounds(screen.windowId);
                        if (wBounds.height() > 400 && scrollDetail(wBounds, 0.68f, 0.44f)) {
                            schedule(1_050);
                            return;
                        }
                    }
                    finishInspectCheckout(run, "已识别当前结算页：" + run.inspectedBaseline.merchant + " · " + run.inspectedBaseline.dishName, true);
                    return;
                }
                schedule(1_200);
            }, ignored -> {
                if (session != run) return;
                run.visualPending = false;
                if (run.inspectCardScrolled && run.inspectedBaseline != null) {
                    finishInspectCheckout(run, "已识别当前结算页：" + run.inspectedBaseline.merchant + " · " + run.inspectedBaseline.dishName, true);
                    return;
                }
                schedule(1_200);
            });
            return;
        }
        if (run.inspectedBaseline != null) {
            finishInspectCheckout(run, "已识别当前结算页：" + run.inspectedBaseline.merchant + " · " + run.inspectedBaseline.dishName, true);
            return;
        }
        // Fall back to the currently visible window, without reusing a previous shop.
        ReceiptRows.CheckoutSnapshot snap = ReceiptRows.extractCheckoutHeaderAndDish(screen.positioned(), screen.viewport.width());
        LivePriceQuoteParser.PlatformQuote parsed = LivePriceQuoteParser.parseScreen(
                platformLabel, snap.merchant, snap.dishName, screen.labels, screen.receiptFields(),
                Collections.emptyList(), "", System.currentTimeMillis());
        if (run.inspectMerchant.isEmpty()) run.inspectMerchant = snap.merchant;
        if (run.inspectDish.isEmpty()) run.inspectDish = snap.dishName;
        boolean finalPrice = parsed != null && parsed.kind == LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL
                && parsed.finalTotalFen != null;
        run.inspectHasTotal |= finalPrice;
        if (!StoreNavigation.keyword(snap.merchant).isEmpty() && !snap.dishName.isEmpty() && finalPrice) {
            run.inspectedBaseline = new CheckoutBaseline(
                    platformLabel, snap.merchant, snap.dishName,
                    "", parsed.finalTotalFen, System.currentTimeMillis());
            run.bestQuote = parsed;
            finishInspectCheckout(run, "已识别当前结算页", true);
            return;
        }
        schedule(CHECK_INTERVAL);
    }

    private void finishInspectCheckout(Session run, String reason, boolean identified) {
        if (session != run) return;
        session = null;
        handler.removeCallbacks(checkScreen);
        OneTapPipeline pipeline = activePipeline;
        if (run.fromPipeline && pipeline != null) {
            if (identified && run.inspectedBaseline != null) {
                CheckoutBaseline base = run.inspectedBaseline;
                pipeline.checkoutBaseline = base;
                pipeline.targetMerchant = base.merchant;
                pipeline.targetDish = base.dishName;
                long baseFen = (run.bestQuote != null && run.bestQuote.itemSubtotalFen != null && run.bestQuote.itemSubtotalFen > 0)
                        ? run.bestQuote.itemSubtotalFen
                        : (base.currentTotalFen == null ? 0L : base.currentTotalFen);
                pipeline.targetBaseFen = baseFen;
                if (!base.dishImagePath.isEmpty()) {
                    pipeline.dishImages.put("dish:" + base.dishName, base.dishImagePath);
                }
                if (run.bestQuote != null) pipeline.liveQuotes.add(run.bestQuote);
                pipeline.capturedLines.addAll(run.capturedLines);

                // Dynamically queue:
                // 1) Same-platform stackable promo (188906 or 11525) + REPRICE_QUOTE back at the SAME store to verify real post-voucher checkout price!
                // 2) Cross-platform stackable promo + REPRICE_QUOTE on the OTHER platform's real checkout screen!
                boolean currentIsTaobao = TAOBAO.equals(run.packageName);
                String samePkg = currentIsTaobao ? TAOBAO : MEITUAN;
                String sameCode = currentIsTaobao ? PromoCodeCatalog.TAOBAO_STACK_CODE : PromoCodeCatalog.MEITUAN_STACK_CODE;
                String otherPkg = currentIsTaobao ? MEITUAN : TAOBAO;
                String otherCode = currentIsTaobao ? PromoCodeCatalog.MEITUAN_STACK_CODE : PromoCodeCatalog.TAOBAO_STACK_CODE;

                pipeline.steps.add(new PipelineStep(Mode.PROMO_CLAIM, samePkg, sameCode, 1));
                pipeline.steps.add(new PipelineStep(Mode.REPRICE_QUOTE, samePkg, sameCode, 1));
                if (getPackageManager().getLaunchIntentForPackage(otherPkg) != null) {
                    pipeline.steps.add(new PipelineStep(Mode.PROMO_CLAIM, otherPkg, otherCode, 1));
                    pipeline.steps.add(new PipelineStep(Mode.REPRICE_QUOTE, otherPkg, otherCode, 1));
                }
                // Step back out of checkout before starting promo search.
                performGlobalAction(GLOBAL_ACTION_BACK);
                advanceOrFinishPipeline(reason, !run.cancelledByUser);
                return;
            }
            finishPipeline(reason, true);
            return;
        }
        pendingResult = new Result("checkout_compare", reason,
                run.packageName.equals(TAOBAO) ? "淘宝闪购（淘宝入口）" : "美团",
                Collections.emptyList(), Collections.emptyList(), Collections.emptyMap(),
                null, Collections.emptyList(), run.bestQuote,
                run.bestQuote == null ? Collections.emptyList() : List.of(run.bestQuote),
                new ArrayList<>(run.capturedLines), run.inspectedBaseline);
        returnToMainActivity();
    }

    private void handlePromoClaim(Session run, Screen screen, long now) {
        long limitMs = run.fromPipeline ? (TAOBAO.equals(run.packageName) ? 38_000L : 24_000L) : 55_000L;
        if (now - run.started > limitMs) {
            if (run.fromPipeline && nextPipelineStepIsSameApp(run.packageName) && !run.promoClaimTapped) {
                performGlobalAction(GLOBAL_ACTION_BACK);
            }
            finishPromo(run, "已核对多条叠加优惠", true);
            return;
        }
        collectSanitizedScreenLines(run, screen.labels);

        // Only parse or claim vouchers after submitting the promo code search.
        if (run.searchSubmitted) {
            // Taobao 188906 page flow:
            // 1) If targetMerchant + 领取下单 is visible, tap that store's button to activate the voucher and open the store.
            // 2) Otherwise tap the in-page search button at (62%, 7.9%), search targetMerchant, then tap 领取下单.
            boolean taobaoStoreScoped = TAOBAO.equals(run.packageName) && !run.targetMerchant.isEmpty();
            if (taobaoStoreScoped) {
                if (run.promoClaimTapped) {
                    schedule(CHECK_INTERVAL);
                    return;
                }
                Label storeClaimBtn = findMatchingStoreClaimButton(screen, run.targetMerchant);
                if (storeClaimBtn != null) {
                    run.promoClaimTapped = true;
                    if (activePipeline != null) activePipeline.enteredTaobaoStoreFromPromo = true;
                    PromoCodeCatalog.ClaimedVoucher v = PromoCodeCatalog.parseVoucherFromScreen(
                            screen.labels, run.promoEntry, run.targetBaseFen, System.currentTimeMillis());
                    if (v != null) run.capturedVoucher = v;
                    tapSafe(storeClaimBtn);
                    Log.d(DIAGNOSTICS, "promo 188906 tapped " + storeClaimBtn.text + " for store=" + run.targetMerchant);
                    handler.postDelayed(() -> {
                        if (session == run) {
                            finishPromo(run, "已在叠加活动页领取门店优惠并进入店铺", true);
                        }
                    }, 2_300);
                    return;
                }
                if (!run.promoInPageStoreSearched) {
                    AccessibilityNodeInfo inPageEdit = screen.firstEditable();
                    if (inPageEdit != null && run.promoInPageSearchTapped) {
                        String storeKw = LivePriceQuoteParser.searchKeywordForMerchant(run.targetMerchant);
                        Bundle args = new Bundle();
                        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, storeKw);
                        if (!storeKw.isEmpty() && inPageEdit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                            Label submit = findRightSideSearchSubmit(screen);
                            run.promoInPageStoreSearched = true;
                            run.promoOcrAttempts = 0;
                            run.phaseSince = SystemClock.elapsedRealtime();
                            if (submit != null) tapSafe(submit);
                            Log.d(DIAGNOSTICS, "promo 188906 in-page search submitted store=" + storeKw + " submit=" + (submit != null));
                            schedule(2_200);
                            return;
                        }
                    }
                    boolean on188906Page = run.windowClass.contains("Triver")
                            || screen.labels.stream().anyMatch(s -> s.contains("全店通用") || s.contains("综合排序")
                                    || s.contains("红包最大") || s.contains("社群福利") || s.contains("限量叠加红包"));
                    if (on188906Page && !run.promoInPageSearchTapped && screen.viewport.width() > 200) {
                        run.promoInPageSearchTapped = true;
                        run.phaseSince = SystemClock.elapsedRealtime();
                        // Tap top center-right in-page search icon at (62%, 7.9%) to avoid the address selector.
                        Path p = new Path();
                        p.moveTo(screen.viewport.left + screen.viewport.width() * 0.62f,
                                screen.viewport.top + screen.viewport.height() * 0.079f);
                        dispatch(p, 70);
                        Log.d(DIAGNOSTICS, "promo 188906 tapped top center-right 搜索 (62%, 7.9%)");
                        schedule(1_600);
                        return;
                    }
                }
            }
            if (!taobaoStoreScoped) {
                PromoCodeCatalog.ClaimedVoucher found = PromoCodeCatalog.parseVoucherFromScreen(
                        screen.labels, run.promoEntry, run.targetBaseFen, System.currentTimeMillis());
                if (found != null && (run.capturedVoucher == null || found.discountFen > run.capturedVoucher.discountFen)) {
                    run.capturedVoucher = found;
                    Log.d(DIAGNOSTICS, "promo voucher detected code=" + run.promoEntry.code + " rule=" + found.displayRule());
                }

                if (!run.promoClaimTapped) {
                    for (Label label : screen.nodes) {
                        if (screen.containsAnchor(label) && OrderPageRules.isSafeCouponClaimAction(label.text)) {
                            run.promoClaimTapped = true;
                            Log.d(DIAGNOSTICS, "promo safe-claim tap code=" + run.promoEntry.code + " text=" + label.text);
                            tapSafe(label);
                            schedule(1_450);
                            return;
                        }
                    }
                }
                if (run.capturedVoucher != null) {
                    if (run.fromPipeline && nextPipelineStepIsSameApp(run.packageName)) {
                        performGlobalAction(GLOBAL_ACTION_BACK);
                    }
                    finishPromo(run, "已识别多条叠加优惠：" + run.capturedVoucher.displayRule(), true);
                    return;
                }
            }
        }

        // Assist searching the secret promo code into the app's search bar.
        if (!run.searchSubmitted && tryAssistedSearch(run, screen)) {
            schedule(1_400);
            return;
        }

        // On Android 14+, Meituan 11525 and Taobao 188906 promo pages are WebView/Canvas — read via 2D positioned OCR!
        // On Taobao 188906 with a targetMerchant, wait until in-page search has submitted before concluding the store isn't participating!
        boolean waitForTaobaoInPageSearch = TAOBAO.equals(run.packageName) && !run.targetMerchant.isEmpty()
                && !run.promoInPageStoreSearched && (now - run.phaseSince < 12_000L);
        if (run.allowImageReading && run.searchSubmitted && !waitForTaobaoInPageSearch && !run.visualPending
                && run.promoOcrAttempts < 4 && now - run.phaseSince >= 1_600) {
            run.promoOcrAttempts++;
            run.visualPending = true;
            OrderWindowOcr.capture(this, screen.windowId, visualWorker, frame -> {
                if (session != run) return;
                run.visualPending = false;
                List<String> ocrLines = new ArrayList<>();
                for (ReceiptRows.Label row : frame.rows) ocrLines.add(row.text);
                collectSanitizedScreenLines(run, ocrLines);
                PromoCodeCatalog.ClaimedVoucher ocrVoucher = PromoCodeCatalog.parseVoucherFromPositionedLabels(
                        frame.rows, frame.width, run.promoEntry, run.targetMerchant, run.targetBaseFen, System.currentTimeMillis());
                Log.d(DIAGNOSTICS, "promo ocr code=" + run.promoEntry.code + " attempt=" + run.promoOcrAttempts
                        + " inPageSearched=" + run.promoInPageStoreSearched
                        + " rows=" + frame.rows.size() + " voucher=" + (ocrVoucher == null ? "none" : ocrVoucher.displayRule() + " [" + ocrVoucher.note + "]"));
                if (ocrVoucher != null) {
                    // On Taobao 188906, only claim when targetMerchant appears on the page.
                    boolean matchedStore = !TAOBAO.equals(run.packageName) || run.targetMerchant.isEmpty()
                            || frame.rows.stream().anyMatch(r -> r.top >= frame.height * 0.14
                                    && StoreNavigation.matches(run.targetMerchant, r.text));
                    if (matchedStore) {
                        run.capturedVoucher = ocrVoucher;
                        if (TAOBAO.equals(run.packageName) && !run.promoClaimTapped) {
                            tapMatchingStorePromoClaimIfSafe(run, screen.windowId, frame);
                            if (run.promoClaimTapped && activePipeline != null) {
                                activePipeline.enteredTaobaoStoreFromPromo = true;
                                // Do NOT press Back — 领取下单 opens the store directly with the voucher active!
                                handler.postDelayed(() -> {
                                    if (session == run) {
                                        finishPromo(run, "已通过画面识别叠加优惠：" + ocrVoucher.displayRule(), true);
                                    }
                                }, 2_300);
                                return;
                            }
                        }
                    } else {
                        Log.d(DIAGNOSTICS, "promo 188906 target store not participating: " + run.targetMerchant);
                    }
                    // Press Back once if next pipeline step is the same app AND we did NOT enter the store via 领取下单!
                    if (run.fromPipeline && nextPipelineStepIsSameApp(run.packageName) && !run.promoClaimTapped) {
                        performGlobalAction(GLOBAL_ACTION_BACK);
                    }
                    finishPromo(run, matchedStore
                            ? "已通过画面识别叠加优惠：" + ocrVoucher.displayRule()
                            : "当前门店暂未命中本轮叠加券", true);
                    return;
                }
                schedule(1_400);
            }, ignored -> {
                if (session != run) return;
                run.visualPending = false;
                schedule(1_400);
            });
            return;
        }

        if (!run.prompted) {
            run.prompted = true;
            message("正在自动核对多条叠加优惠…");
        }
        schedule(CHECK_INTERVAL);
    }

    /** Finds 「领取下单」 or 「去使用」 inside the matching store card on Taobao 188906 (TriverMainActivity). */
    private static Label findMatchingStoreClaimButton(Screen screen, String targetMerchant) {
        if (screen == null || targetMerchant == null || targetMerchant.isEmpty() || screen.viewport.width() <= 0) return null;
        int vw = screen.viewport.width();
        int vh = screen.viewport.height();
        Label matchedStore = null;
        double bestSim = 0.0;
        for (Label label : screen.nodes) {
            if (label.bounds.top < screen.viewport.top + vh * 0.13 || label.bounds.bottom > screen.viewport.top + vh * 0.88) continue;
            if (label.bounds.left > screen.viewport.left + vw * 0.55) continue;
            if ((label.node != null && label.node.isEditable()) || !StoreNavigation.matches(targetMerchant, label.text)) continue;
            double sim = LivePriceQuoteParser.merchantSimilarity(targetMerchant, label.text);
            if (sim > bestSim) {
                bestSim = sim;
                matchedStore = label;
            }
        }
        if (matchedStore == null) return null;
        int bandTop = matchedStore.bounds.top - 20;
        int bandBottom = matchedStore.bounds.bottom + (int) (vw * 0.58);
        for (Label label : screen.nodes) {
            if (label.bounds.top < bandTop || label.bounds.bottom > bandBottom) continue;
            if (label.bounds.left < screen.viewport.left + vw * 0.65) continue;
            String t = label.text == null ? "" : label.text.trim();
            if ("领取下单".equals(t) || "去使用".equals(t) || "立即使用".equals(t)) {
                return label;
            }
        }
        return null;
    }

    private void tapMatchingStorePromoClaimIfSafe(Session run, int windowId, OrderWindowOcr.Frame frame) {
        int bandTop = 0;
        int bandBottom = 0;
        if (!run.targetMerchant.isEmpty()) {
            for (ReceiptRows.Label r : frame.rows) {
                if (r.top >= frame.height * 0.15 && StoreNavigation.matches(run.targetMerchant, r.text)) {
                    bandTop = Math.max(0, r.top - 40);
                    bandBottom = Math.min(frame.height, r.bottom + (int) (frame.width * 0.65));
                    break;
                }
            }
        }
        Rect wBounds = activeWindowBounds(windowId);
        if (wBounds.width() < 100 || wBounds.height() < 200) return;
        for (ReceiptRows.Label r : frame.rows) {
            if (r.top < bandTop || r.bottom > bandBottom) continue;
            if (OrderPageRules.isSafeCouponClaimAction(r.text)) {
                run.promoClaimTapped = true;
                float tx = wBounds.left + ((r.left + r.right) / 2f) * wBounds.width() / frame.width;
                float ty = wBounds.top + ((r.top + r.bottom) / 2f) * wBounds.height() / frame.height;
                Path p = new Path();
                p.moveTo(tx, ty);
                dispatch(p, 70);
                Log.d(DIAGNOSTICS, "promo ocr safe-claim tap code=" + run.promoEntry.code + " text=" + r.text);
                return;
            }
        }
    }

    private boolean nextPipelineStepIsSameApp(String pkg) {
        OneTapPipeline p = activePipeline;
        if (p == null || p.stepIndex >= p.steps.size()) return false;
        return pkg.equals(p.steps.get(p.stepIndex).packageName);
    }

    private void handleRepriceQuote(Session run, Screen screen, long now) {
        long limitMs = run.fromPipeline ? 78_000L : 140_000L;
        if (now - run.started > limitMs) {
            if (run.mode == Mode.GO_TO_ORDER) {
                finishGoToOrder(run, "已为你打开" + (run.platform.equals("meituan") ? "美团" : "淘宝闪购") + "，请核对商品后自行下单");
                return;
            }
            boolean hasRealCheckout = run.bestQuote != null
                    && run.bestQuote.kind == LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL;
            if (!hasRealCheckout) run.bestQuote = null;
            finishReprice(run, hasRealCheckout ? "已实测真实结算价" : "未进入目标平台结算页（不臆测价格）", true);
            return;
        }
        collectSanitizedScreenLines(run, screen.labels);
        String platformName = run.platform.equals("meituan") ? OrderAnalysis.MEITUAN : OrderAnalysis.TAOBAO_ELEME;
        if (run.visualPending) {
            schedule(CHECK_INTERVAL);
            return;
        }

        // Stage 5: Detect checkout screen only after entering the target store/checkout.
        boolean alreadyTargetCheckout = run.mode == Mode.GO_TO_ORDER
                && OrderPageRules.isCheckoutPreviewScreen(screen.labels)
                && screenMatchesMerchant(screen.labels, run.targetMerchant);
        boolean onRealCheckout = alreadyTargetCheckout
                || ((run.repriceCheckoutTapped || run.repriceAddTapped || run.storeConfirmed)
                    && OrderPageRules.isCheckoutPreviewScreen(screen.labels));
        if (onRealCheckout) {
            if (run.mode == Mode.GO_TO_ORDER) {
                finishGoToOrder(run, "已为你到达" + platformName + "最优惠下单页，请核对优惠后自行付款");
                return;
            }
            captureRepriceCheckoutScreen(run, screen, platformName);
            return;
        }

        boolean mt = MEITUAN.equals(run.packageName);
        boolean results = mt && StoreNavigation.meituanResults(screen.labels);
        if (results) {
            if (run.mtListSince == 0) run.mtListSince = now;
            if (now - run.mtListSince > 14_000L) {
                finish("美团未能确认同名外卖门店，已跳过", true);
                return;
            }
            run.searchSubmitted = true;
            run.leaveStore();
            if (handleMeituanResults(run, screen, screen.positioned(), screen.viewport.width(),
                    screen.viewport.height(), screen.viewport)) return;
        }

        // STAGE 0: Before searching store, exit any stale checkout/store from an earlier session!
        // Fast-forward if already inside the exact matching store!
        if (!run.searchSubmitted) {
            if (StoreNavigation.confirmsStore(screen.labels, run.targetMerchant, false)) {
                run.searchSubmitted = true;
                run.storeConfirmed = true;
                run.phaseSince = SystemClock.elapsedRealtime();
                Log.d(DIAGNOSTICS, run.platform + " already in target store " + run.targetMerchant + ", fast-forwarding to dish search");
                schedule(600);
                return;
            }
            if (OrderPageRules.isCheckoutPreviewScreen(screen.labels)
                    || (StoreNavigation.menu(screen.labels)
                        && !screenMatchesMerchant(screen.labels, run.targetMerchant))) {
                if (run.backToHomeAttempts++ < 6) {
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    Log.d(DIAGNOSTICS, run.platform + " exit stale store/checkout before searching " + run.searchKeyword);
                    schedule(1_050);
                    return;
                }
            }
            if (tryAssistedSearch(run, screen)) {
                schedule(1_600);
                return;
            }
            // Some results WebViews expose no editable search field or accessibility nodes.
            if (mt && run.allowImageReading && run.mtResumeChecks < 3) {
                run.mtResumeChecks++;
                run.visualPending = true;
                OrderWindowOcr.capture(this, screen.windowId, visualWorker, frame -> {
                    if (session != run) return;
                    run.visualPending = false;
                    List<String> lines = new ArrayList<>();
                    for (ReceiptRows.Label row : frame.rows) lines.add(row.text);
                    if (StoreNavigation.meituanResults(lines)) {
                        run.searchSubmitted = true;
                        if (handleMeituanResults(run, screen, frame.rows, frame.width, frame.height,
                                activeWindowBounds(screen.windowId))) return;
                    }
                    schedule(1_200);
                }, ignored -> {
                    if (session != run) return;
                    run.visualPending = false;
                    schedule(1_200);
                });
                return;
            }
            if (!run.prompted) {
                run.prompted = true;
                message("正在" + platformName + "搜索「" + run.searchKeyword + "」以进入真实结算页比价…");
            }
            schedule(CHECK_INTERVAL);
            return;
        }

        if (skipWrongMenu(run, screen.labels, screen.positioned(), screen.viewport.height())) return;
        if (StoreNavigation.outsideStore(screen.labels)) {
            run.leaveStore();
        } else if (StoreNavigation.menu(screen.labels)) {
            if (StoreNavigation.confirmsStore(screen.labels, run.targetMerchant,
                    run.matchedCardTapped || run.storeConfirmed)) {
                run.storeConfirmed = true;
            } else {
                run.leaveStore();
            }
        }

        // Preview a verified Taobao cart before adding anything. Retry only a visible checkout button.
        if (run.repriceCheckoutTapped && now - run.checkoutTapAt > 9_000) {
            finish("无法确认结算页，跳过本次比价", true);
            return;
        }
        if (mt && !results && !run.storeConfirmed && !run.matchedCardTapped
                && !StoreNavigation.suggestions(screen.labels) && !StoreNavigation.menu(screen.labels)
                && !OrderPageRules.isCheckoutPreviewScreen(screen.labels)
                && handleMeituanResults(run, screen, screen.positioned(), screen.viewport.width(),
                    screen.viewport.height(), screen.viewport)) return;
        if (canPreview(run, screen.labels)) {
            // Confirm spec modal first if visible (e.g. "选好了" / "加入购物车")
            if (run.repriceAddTapped && !run.repriceSpecConfirmed && tryConfirmSpecModal(run, screen)) {
                schedule(1_300);
                return;
            }
            for (Label label : screen.nodes) {
                if (screen.containsNavTarget(label) && label.bounds.centerY() > screen.viewport.top + screen.viewport.height() * .82
                        && OrderPageRules.isSafeCheckoutBarTrigger(label.text)
                        && (run.checkoutAttempts == 0 ? tapSafe(label) : tap(label))) {
                    recordCheckoutTap(run);
                    return;
                }
            }
        }

        // STAGE 2: Once inside the matching store, search for the exact target dish inside the store!
        if (!run.repriceCheckoutTapped && run.storeConfirmed && !run.inStoreDishSearched && !run.targetDish.isEmpty()
                && tryInStoreDishSearch(run, screen)) {
            schedule(1_800);
            return;
        }

        // STAGE 3 (Accessibility fast path): If we searched the dish and a safe spec-confirm or add button is visible
        if (!run.repriceCheckoutTapped && run.inStoreDishSearched && !run.repriceSpecConfirmed && tryConfirmSpecModal(run, screen)) {
            schedule(1_300);
            return;
        }

        // OCR-guided progression for Canvas/WebView screens (Stages 1, 2, 3, 4, and Stage 5 checkout detection)
        if (run.allowImageReading && !run.visualPending && run.repriceStoreOcrAttempts < 14
                && now - run.phaseSince >= 1_500) {
            run.repriceStoreOcrAttempts++;
            run.visualPending = true;
            OrderWindowOcr.capture(this, screen.windowId, visualWorker, frame -> {
                if (session != run) return;
                run.visualPending = false;
                List<String> ocrLines = new ArrayList<>();
                for (ReceiptRows.Label r : frame.rows) ocrLines.add(r.text);
                collectSanitizedScreenLines(run, ocrLines);

                // Check if OCR confirms we have arrived at the REAL checkout screen (e.g. WebView checkout with few accessibility nodes)!
                if ((run.repriceCheckoutTapped || run.repriceAddTapped || run.storeConfirmed)
                        && OrderPageRules.isCheckoutPreviewScreen(ocrLines)) {
                    if (run.mode == Mode.GO_TO_ORDER) {
                        finishGoToOrder(run, "已为你到达" + platformName + "最优惠下单页，请核对优惠后自行付款");
                        return;
                    }
                    handleRepriceCheckoutOcrFrame(run, screen, frame, ocrLines, platformName);
                    return;
                }

                Rect wBounds = activeWindowBounds(screen.windowId);
                Log.d(DIAGNOSTICS, "live-reprice ocr platform=" + platformName
                        + " store=" + run.storeConfirmed + " dishSearch=" + run.inStoreDishSearched
                        + " add=" + run.repriceAddTapped + " chkTap=" + run.repriceCheckoutTapped
                        + " rows=" + frame.rows.size());

                // A suggestion can look exactly like a store title. It only advances the store search.
                List<String> page = new ArrayList<>(ocrLines);
                page.addAll(screen.labels);
                if (mt && StoreNavigation.meituanResults(page)) {
                    run.leaveStore();
                    if (!handleMeituanResults(run, screen, frame.rows, frame.width, frame.height, wBounds)) {
                        if (run.repriceStoreOcrAttempts >= 5) {
                            finish(run.mode == Mode.GO_TO_ORDER ? "未找到同名外卖店，请手动选择" : "未找到同名外卖店，已跳过", true);
                        } else schedule(1_300);
                    }
                    return;
                }
                if (StoreNavigation.outsideStore(page)) run.leaveStore();
                if (StoreNavigation.suggestions(page)) {
                    if (run.suggestionTaps < 2 && wBounds.width() > 100) {
                        for (ReceiptRows.Label row : frame.rows) {
                            if (row.top < frame.height * .12 || row.top > frame.height * .65
                                    || row.left > frame.width * .55 || !StoreNavigation.matches(run.targetMerchant, row.text)) continue;
                            run.suggestionTaps++;
                            tapFrameCenter(wBounds, frame, row);
                            run.phaseSince = SystemClock.elapsedRealtime();
                            break;
                        }
                    }
                    schedule(1_800);
                    return;
                }
                if (skipWrongMenu(run, page, frame.rows, frame.height)) return;
                if (StoreNavigation.menu(page)) {
                    if (!StoreNavigation.confirmsStore(page, run.targetMerchant, run.matchedCardTapped || run.storeConfirmed)) {
                        run.leaveStore();
                        schedule(1_500);
                        return;
                    }
                    run.storeConfirmed = true;
                }

                // Stage 4 via OCR: tap "去结算" on bottom bar if visible!
                if (canPreview(run, page) && wBounds.width() > 100) {
                    // First check spec modal button via OCR ("选好了" / "加入购物车")
                    if (run.repriceAddTapped && !run.repriceSpecConfirmed) {
                        for (ReceiptRows.Label r : frame.rows) {
                            if (r.top > frame.height * 0.45 && OrderPageRules.isSafeSpecConfirmAction(r.text)) {
                                run.repriceSpecConfirmed = true;
                                tapFrameCenter(wBounds, frame, r);
                                Log.d(DIAGNOSTICS, "live-reprice ocr tapped spec confirm text=" + r.text);
                                run.phaseSince = SystemClock.elapsedRealtime();
                                schedule(1_500);
                                return;
                            }
                        }
                    }
                    for (ReceiptRows.Label r : frame.rows) {
                        if (r.top > frame.height * 0.82 && OrderPageRules.isSafeCheckoutBarTrigger(r.text)
                                && tapFrameCenter(wBounds, frame, r)) {
                            recordCheckoutTap(run);
                            return;
                        }
                    }
                }
                if (run.repriceCheckoutTapped) {
                    schedule(1_000);
                    return;
                }

                // Clicking a result is only an attempt. Verify the next screen before searching for food.
                if (!run.storeConfirmed && run.storeCardTaps < 3 && wBounds.width() > 100) {
                    boolean meituan = MEITUAN.equals(run.packageName);
                    ReceiptRows.Label chosenStore = StoreNavigation.deliveryCard(frame.rows, frame.width,
                            frame.height, run.targetMerchant, meituan);
                    if (chosenStore != null && tapFrameCenter(wBounds, frame, chosenStore)) {
                        recordCard(run, chosenStore.text);
                        return;
                    }
                }

                // Window OCR excludes the keyboard. Only trust text in the real search header.
                if (run.storeConfirmed && run.inStoreSearchTapped && !run.inStoreDishSearched
                        && !StoreNavigation.outsideStore(page) && wBounds.width() > 100) {
                    String query = cleanDishQuery(run.targetDish);
                    if (StoreNavigation.dishField(page, true, true)) run.dishFieldSeen = true;
                    if (run.dishFieldSeen && StoreNavigation.queryVisible(frame.rows, frame.height, query)) {
                        for (ReceiptRows.Label row : frame.rows) {
                            if (row.top < frame.height * .14 && row.left > frame.width * .65
                                    && "搜索".equals(row.text.trim())) {
                                tapFrameCenter(wBounds, frame, row);
                                run.inStoreDishSearched = true;
                                run.repriceStoreOcrAttempts = 0;
                                run.phaseSince = SystemClock.elapsedRealtime();
                                schedule(1_600);
                                return;
                            }
                        }
                    } else if (run.dishFieldSeen && StoreNavigation.dishField(page, true, true)) {
                        if (tryInStoreDishSearch(run, screen)) {
                            schedule(1_000);
                            return;
                        }
                        if (!run.pastePrompted && run.dishInputAttempts >= 2) {
                            run.pastePrompted = true;
                            copyClipboard(this, "饭价簿搜菜", query);
                            showSwitchOverlayPill("饭价簿 · 请在店内粘贴菜名并点搜索", getPackageName());
                            run.repriceStoreOcrAttempts = 0;
                        }
                    }
                }

                // Stage 3 fast path via OCR: if target dish is ALREADY visible inside the store (even before in-store search!), add it directly!
                boolean allowDishMatch = run.storeConfirmed && !run.repriceAddTapped && wBounds.width() > 100
                        && (run.inStoreDishSearched || run.targetDish.isEmpty()
                            || (!run.inStoreSearchTapped && StoreNavigation.menu(page)));
                if (allowDishMatch) {
                    ReceiptRows.Label dishRow = findBestDishRowInStore(frame, run.targetDish);
                    if (dishRow != null) {
                        run.inStoreDishSearched = true;
                        run.repriceAddTapped = true;
                        // Look for "选规格" or "加入购物车" in this dish's vertical band first
                        ReceiptRows.Label specBtn = null;
                        int bandTop = Math.max(0, dishRow.top - 10);
                        int bandBottom = Math.min(frame.height, dishRow.bottom + (int) (frame.width * 0.24));
                        for (ReceiptRows.Label r : frame.rows) {
                            if (r.top >= bandTop && r.bottom <= bandBottom && r.left >= frame.width * 0.65
                                    && OrderPageRules.isSafeAddToCartButton(r.text)) {
                                specBtn = r;
                                break;
                            }
                        }
                        if (specBtn != null) {
                            tapFrameCenter(wBounds, frame, specBtn);
                            Log.d(DIAGNOSTICS, "live-reprice ocr tapped dish button text=" + specBtn.text + " dish=" + dishRow.text);
                        } else {
                            // Tap red/orange circular "+" button on right edge aligned with the dish's price row (x=93.8%)
                            int priceY = dishRow.bottom + (int) (frame.width * 0.09);
                            for (ReceiptRows.Label r : frame.rows) {
                                if (r.top >= dishRow.bottom - 8 && r.top <= bandBottom && r.text.matches(".*[¥￥]\\s*[0-9].*")) {
                                    priceY = (r.top + r.bottom) / 2;
                                    break;
                                }
                            }
                            float tx = wBounds.left + wBounds.width() * 0.938f;
                            float ty = wBounds.top + priceY * (float) wBounds.height() / frame.height;
                            Path p = new Path();
                            p.moveTo(tx, ty);
                            dispatch(p, 70);
                            Log.d(DIAGNOSTICS, "live-reprice ocr tapped + for dish=" + dishRow.text);
                        }
                        run.phaseSince = SystemClock.elapsedRealtime();
                        schedule(1_800);
                        return;
                    }
                }

                // Stage 2 via OCR: inside store page, copy dish query to clipboard and tap top-bar magnifying glass icon!
                if (run.storeConfirmed && !run.inStoreSearchTapped && !run.targetDish.isEmpty()
                        && wBounds.width() > 100 && StoreNavigation.menu(page)) {
                    String dishQuery = cleanDishQuery(run.targetDish);
                    if (!dishQuery.isEmpty()) copyClipboard(this, "饭价簿搜菜", dishQuery);
                    run.inStoreSearchTapped = true;
                    run.repriceStoreOcrAttempts = 0;
                    float tx = wBounds.left + wBounds.width() * (MEITUAN.equals(run.packageName) ? 0.467f : 0.498f);
                    float ty = wBounds.top + wBounds.height() * 0.080f;
                    Path p = new Path();
                    p.moveTo(tx, ty);
                    dispatch(p, 70);
                    Log.d(DIAGNOSTICS, "live-reprice tapped in-store search icon clipboard=" + dishQuery);
                    run.phaseSince = SystemClock.elapsedRealtime();
                    schedule(1_800);
                    return;
                }
                schedule(1_500);
            }, ignored -> {
                if (session != run) return;
                run.visualPending = false;
                schedule(1_500);
            });
            return;
        }
        schedule(CHECK_INTERVAL);
    }

    private void finishGoToOrder(Session run, String toastMsg) {
        if (session != run) return;
        session = null;
        handler.removeCallbacks(checkScreen);
        hideOverlayPill();
        Log.d(DIAGNOSTICS, "go-to-order arrived platform=" + run.platform + " merchant=" + run.targetMerchant);
        message(toastMsg);
    }

    private boolean handleMeituanResults(Session run, Screen screen, List<ReceiptRows.Label> rows,
                                          int width, int height, Rect bounds) {
        if (bounds.width() < 100 || bounds.height() < 200 || width <= 0 || height <= 0) return false;
        ReceiptRows.Label card = StoreNavigation.meituanTitle(rows, width, height, run.targetMerchant);
        if (card == null) {
            Log.d(DIAGNOSTICS, "meituan results no card target=" + run.targetMerchant + " rows=" + rows.size());
            return false;
        }
        if (run.storeCardTaps >= 2) {
            finish("两次点击后仍在美团列表，已跳过该店", true);
            return true;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            String rootPkg = String.valueOf(root.getPackageName());
            // Allow when Meituan is active, or when our own overlay pill briefly owns root focus.
            if (!MEITUAN.equals(rootPkg) && !getPackageName().equals(rootPkg)) return false;
        }
        // Retry toward the start of the title, never on the coupon, product row or badge.
        float ratio = run.storeCardTaps == 0 ? .50f : .20f;
        float x = bounds.left + (card.left + (card.right - card.left) * ratio) * bounds.width() / width;
        float y = bounds.top + (card.top + card.bottom) * .5f * bounds.height() / height;
        Path path = new Path();
        path.moveTo(x, y);
        if (!dispatch(path, 85)) return false;
        Log.d(DIAGNOSTICS, "meituan results tapped card=" + card.text + " tap#" + (run.storeCardTaps + 1));
        recordCard(run, card.text);
        showSwitchOverlayPill("饭价簿 · 正在核对美团外卖门店", getPackageName());
        return true;
    }

    private void recordCard(Session run, String text) {
        // Keep the source order unchanged. Use the selected branch for this platform only.
        String selected = StoreNavigation.cardName(text);
        if (!selected.isEmpty()) run.targetMerchant = selected;
        run.matchedCardTapped = true;
        run.storeCardTaps++;
        run.checkoutAttempts = 0;
        run.repriceStoreOcrAttempts = 0;
        run.phaseSince = SystemClock.elapsedRealtime();
        schedule(2_800);
    }

    private boolean skipWrongMenu(Session run, List<String> lines, List<ReceiptRows.Label> rows, int height) {
        if (!run.matchedCardTapped || !StoreNavigation.menu(lines)) return false;
        if (!StoreNavigation.conflictingTitle(lines, run.targetMerchant)
                && !StoreNavigation.wrongHeader(rows, height, run.targetMerchant)) return false;
        skipQuote(run, "店名与搜索结果不符，已退出并跳过该店");
        return true;
    }

    private void skipQuote(Session run, String reason) {
        run.bestQuote = null;
        performGlobalAction(GLOBAL_ACTION_BACK);
        message(reason);
        finish(reason, true);
    }

    private boolean canPreview(Session run, List<String> lines) {
        return StoreNavigation.checkoutAllowed(lines, run.storeConfirmed, run.repriceAddTapped,
                run.mode == Mode.REPRICE_QUOTE && TAOBAO.equals(run.packageName),
                run.checkoutAttempts, SystemClock.elapsedRealtime() - run.checkoutTapAt);
    }

    private void recordCheckoutTap(Session run) {
        run.existingCart = !run.repriceAddTapped;
        run.repriceCheckoutTapped = true;
        run.checkoutAttempts++;
        run.checkoutTapAt = run.phaseSince = SystemClock.elapsedRealtime();
        run.repriceStoreOcrAttempts = 0;
        schedule(2_300);
    }

    private boolean validateCart(Session run, List<String> lines, boolean mixed,
                                 LivePriceQuoteParser.PlatformQuote quote) {
        if (!mixed && (!run.existingCart || StoreNavigation.dishPresent(lines, run.targetDish))) return true;
        String total = quote != null && quote.kind == LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL
                && quote.finalTotalFen != null
                ? String.format(java.util.Locale.ROOT, "整单 ¥%.2f，", quote.finalTotalFen / 100.0) : "";
        skipQuote(run, total + (mixed ? "含多份商品" : "未找到目标菜品") + "，跳过单份比价");
        return false;
    }

    private void captureRepriceCheckoutScreen(Session run, Screen screen, String platformName) {
        boolean mixed = StoreNavigation.multiplePortions(screen.labels)
                || ReceiptRows.hasMultiplePricedItems(screen.positioned(), screen.viewport.width());
        if (!run.allowImageReading) {
            LivePriceQuoteParser.PlatformQuote parsed = LivePriceQuoteParser.parseScreen(
                    platformName, run.targetMerchant, run.targetDish, screen.labels, screen.receiptFields(),
                    run.claimedPromoCodes, "", System.currentTimeMillis());
            if (!validateCart(run, screen.labels, mixed, parsed)) return;
            if (parsed != null && parsed.kind == LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL) {
                run.bestQuote = parsed;
            }
            performGlobalAction(GLOBAL_ACTION_BACK);
            finishReprice(run, "已安全读取" + platformName + "真实结算价（未触发支付）", true);
            return;
        }
        if (run.visualPending || run.repriceCheckoutOcrAttempts >= 3) return;
        run.repriceCheckoutOcrAttempts++;
        run.visualPending = true;
        OrderWindowOcr.capture(this, screen.windowId, visualWorker, frame -> {
            if (session != run) return;
            run.visualPending = false;
            List<String> ocrLines = new ArrayList<>();
            for (ReceiptRows.Label r : frame.rows) ocrLines.add(r.text);
            handleRepriceCheckoutOcrFrame(run, screen, frame, ocrLines, platformName);
        }, ignored -> {
            if (session != run) return;
            run.visualPending = false;
            performGlobalAction(GLOBAL_ACTION_BACK);
            finishReprice(run, "已结束" + platformName + "结算页读取", true);
        });
    }

    private void handleRepriceCheckoutOcrFrame(Session run, Screen screen, OrderWindowOcr.Frame frame,
                                               List<String> ocrLines, String platformName) {
        boolean mixed = StoreNavigation.multiplePortions(ocrLines) || StoreNavigation.multiplePortions(screen.labels)
                || ReceiptRows.hasMultiplePricedItems(frame.rows, frame.width)
                || ReceiptRows.hasMultiplePricedItems(screen.positioned(), screen.viewport.width());
        for (Map.Entry<String, String> entry : frame.dishImages.entrySet()) {
            run.orderDishImages.putIfAbsent(entry.getKey(), entry.getValue());
        }
        collectSanitizedScreenLines(run, ocrLines);
        run.checkoutMergedLines.clear();
        run.checkoutMergedLines.addAll(screen.labels);
        run.checkoutMergedLines.addAll(ocrLines);
        run.checkoutMergedFields.addAll(ReceiptRows.enrich(frame.rows, frame.width));
        String img = run.orderDishImages.isEmpty() ? "" : run.orderDishImages.values().iterator().next();
        LivePriceQuoteParser.PlatformQuote ocrQuote = LivePriceQuoteParser.parseScreen(
                platformName, run.targetMerchant, run.targetDish,
                new ArrayList<>(run.checkoutMergedLines),
                new ArrayList<>(run.checkoutMergedFields),
                run.claimedPromoCodes, img, System.currentTimeMillis());
        if (!validateCart(run, new ArrayList<>(run.checkoutMergedLines), mixed, ocrQuote)) return;
        Log.d(DIAGNOSTICS, "live-reprice REAL-CHECKOUT platform=" + platformName
                + " scrolled=" + run.repriceCheckoutCardScrolled
                + " total=" + (ocrQuote == null ? "null" : ocrQuote.finalTotalFen)
                + " opt=" + (ocrQuote == null ? "null" : ocrQuote.optimizedTotalFen)
                + " extra=" + (ocrQuote == null ? "" : ocrQuote.extraOffersSummary));
        if (ocrQuote != null && ocrQuote.kind == LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL) {
            run.bestQuote = ocrQuote;
        }
        // Scroll down once in the middle viewport to capture lower discount/membership cards.
        if (!run.repriceCheckoutCardScrolled) {
            run.repriceCheckoutCardScrolled = true;
            Rect wBounds = activeWindowBounds(screen.windowId);
            if (wBounds.height() > 400 && scrollDetail(wBounds, 0.68f, 0.44f)) {
                schedule(1_050);
                return;
            }
        }
        // Exit checkout safely without paying, then finish after brief transition settle so MainActivity launches cleanly!
        performGlobalAction(GLOBAL_ACTION_BACK);
        String msg = run.bestQuote != null
                ? "已安全实测" + platformName + "真实结算价（未触发支付）"
                : "未读到" + platformName + "结算页实付金额";
        handler.postDelayed(() -> {
            if (session == run) finishReprice(run, msg, true);
        }, 650);
    }

    private boolean tryConfirmSpecModal(Session run, Screen screen) {
        for (Label label : screen.nodes) {
            if (screen.containsNavTarget(label) && OrderPageRules.isSafeSpecConfirmAction(label.text)) {
                run.repriceSpecConfirmed = true;
                Log.d(DIAGNOSTICS, "live-reprice tapped spec modal text=" + label.text);
                tapSafe(label);
                return true;
            }
        }
        return false;
    }

    /** Prefers clean exact Accessibility tree text over slightly noisy OCR text (e.g. 风情大排档 vs 风情憤大排档). */
    private static String refineFromAccessibilityLabels(String ocrText, List<String> a11yLabels, boolean isMerchant) {
        if (ocrText == null || ocrText.isEmpty() || a11yLabels == null || a11yLabels.isEmpty()) return ocrText == null ? "" : ocrText;
        String best = ocrText;
        double bestSim = 0.0;
        for (String raw : a11yLabels) {
            if (raw == null) continue;
            String cand = raw.replaceFirst("^(?:淘宝闪购|闪购|美团外卖|美团)\\s*", "").replaceAll("[\\s>›❯＞]+$", "").trim();
            if (cand.length() < 2 || cand.length() > 42 || cand.contains("¥") || cand.contains("￥")) continue;
            if (isMerchant) {
                cand = StoreNavigation.name(cand);
                if (!StoreNavigation.matches(ocrText, cand)) continue;
                if (!StoreNavigation.branch(ocrText).isEmpty() && StoreNavigation.branch(cand).isEmpty()) continue;
            }
            double sim = isMerchant
                    ? LivePriceQuoteParser.merchantSimilarity(ocrText, cand)
                    : LivePriceQuoteParser.dishSimilarity(ocrText, cand);
            if (sim >= (isMerchant ? 0.60 : 0.70)) {
                if (sim > bestSim || (Math.abs(sim - bestSim) < 0.05 && cand.length() < best.length())) {
                    bestSim = sim;
                    best = cand;
                }
            }
        }
        return best;
    }

    private static boolean screenMatchesMerchant(List<String> labels, String targetMerchant) {
        if (targetMerchant == null || targetMerchant.isEmpty() || labels == null) return false;
        for (String s : labels) {
            if (StoreNavigation.matches(targetMerchant, s)) return true;
        }
        return false;
    }



    private static ReceiptRows.Label findBestDishRowInStore(OrderWindowOcr.Frame frame, String targetDish) {
        ReceiptRows.Label best = null;
        double bestScore = 0.0;
        for (ReceiptRows.Label r : frame.rows) {
            if (r.top < frame.height * 0.11 || r.bottom > frame.height * 0.84) continue;
            if (r.text.matches(".*[¥￥].*") || r.text.contains("搜索") || r.text.contains("月售") || r.text.contains("好评")) continue;
            if (targetDish == null || targetDish.isEmpty()) return r;
            double sim = LivePriceQuoteParser.dishSimilarity(targetDish, r.text);
            if (sim >= 0.45 && sim > bestScore) {
                bestScore = sim;
                best = r;
            }
        }
        return best;
    }

    private boolean tapFrameCenter(Rect wBounds, OrderWindowOcr.Frame frame, ReceiptRows.Label r) {
        float tx = wBounds.left + ((r.left + r.right) / 2f) * wBounds.width() / frame.width;
        float ty = wBounds.top + ((r.top + r.bottom) / 2f) * wBounds.height() / frame.height;
        Path p = new Path();
        p.moveTo(tx, ty);
        return dispatch(p, 70);
    }

    private boolean tryInStoreDishSearch(Session run, Screen screen) {
        if (!run.storeConfirmed || StoreNavigation.outsideStore(screen.labels)) return false;
        if (run.inStoreSearchTapped) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null || root.getWindowId() != screen.windowId
                    || !run.packageName.equals(String.valueOf(root.getPackageName()))) return false;
            AccessibilityNodeInfo field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (field == null || !field.isEditable()) field = screen.firstEditable();
            if (field == null || field.isPassword() || !field.isVisibleToUser()
                    || !field.isEditable() || field.getWindowId() != screen.windowId) {
                if (run.dishFieldSeen) run.dishInputAttempts++;
                return false;
            }
            Rect b = new Rect();
            field.getBoundsInScreen(b);
            if (b.isEmpty() || b.centerY() > screen.viewport.top + screen.viewport.height() * .16) return false;
            List<String> labels = new ArrayList<>(screen.labels);
            if (field.getHintText() != null) labels.add(field.getHintText().toString());
            if (StoreNavigation.dishField(labels, true, true)) run.dishFieldSeen = true;
            String query = cleanDishQuery(run.targetDish);
            if (!run.dishFieldSeen || query.isEmpty()) return false;
            if (query.equals(String.valueOf(field.getText()))) {
                Label submit = findRightSideSearchSubmit(screen);
                if (submit == null || !tapSafe(submit)) return false;
                run.inStoreDishSearched = true;
                run.repriceStoreOcrAttempts = 0;
                run.phaseSince = SystemClock.elapsedRealtime();
                return true;
            }
            if (run.dishInputAttempts++ >= 2) return false;
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query);
            if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true;
            if (!field.isFocused()) return false;
            copyClipboard(this, "饭价簿搜菜", query);
            return field.performAction(AccessibilityNodeInfo.ACTION_PASTE);
        }
        if (!run.inStoreSearchTapped && StoreNavigation.menu(screen.labels)) {
            for (Label label : screen.nodes) {
                if (label.bounds.top < screen.viewport.top + screen.viewport.height() / 4
                        && OrderPageRules.isStoreSearchTrigger(label.text)) {
                    if (!tapSafe(label)) continue;
                    run.inStoreSearchTapped = true;
                    run.phaseSince = SystemClock.elapsedRealtime();
                    run.repriceStoreOcrAttempts = 0;
                    copyClipboard(this, "饭价簿搜菜", cleanDishQuery(run.targetDish));
                    Log.d(DIAGNOSTICS, run.platform + " in-store search trigger tapped text=" + label.text);
                    return true;
                }
            }
        }
        return false;
    }

    private static String cleanDishQuery(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("【[^】]{1,12}】", "")
                .replaceAll("[（(][^）)]{1,18}[)）]", "")
                .trim();
        return s.length() > 14 ? s.substring(0, 14) : s;
    }

    private static Label findRightSideSearchSubmit(Screen screen) {
        int midX = screen.viewport.left + screen.viewport.width() / 2;
        int minLeft = midX;
        AccessibilityNodeInfo edit = screen.firstEditable();
        if (edit != null) {
            Rect eb = new Rect();
            edit.getBoundsInScreen(eb);
            if (!eb.isEmpty()) minLeft = Math.min(midX, eb.right - 16);
        }
        Label fallback = null;
        for (Label label : screen.nodes) {
            if (!screen.containsNavTarget(label) || !OrderPageRules.isSearchSubmit(label.text)) continue;
            if (label.bounds.top > screen.viewport.top + screen.viewport.height() / 3) continue;
            if (label.bounds.left >= minLeft) return label;
            if (fallback == null && label.node != null && label.node.isClickable()) fallback = label;
        }
        return fallback;
    }

    private boolean tryAssistedSearch(Session run, Screen screen) {
        if (run.searchKeyword == null || run.searchKeyword.isEmpty()) return false;

        // Reset searchEntryTapped when transitioning into a new window (e.g. Taobao Welcome -> 闪购 TMSActivity)
        if (run.lastSearchWindowId != -1 && run.lastSearchWindowId != screen.windowId) {
            run.searchEntryTapped = false;
        }
        run.lastSearchWindowId = screen.windowId;

        // Meituan 11525 must be searched from the main home search bar rather than an in-store or checkout screen.
        Label mtMainSearchBox = null;
        if (run.platform.equals("meituan")) {
            for (Label label : screen.nodes) {
                if (screen.containsNavTarget(label) && OrderPageRules.isPreferredSearchBox(label.text)
                        && label.text.contains("点击可搜索")) {
                    mtMainSearchBox = label;
                    break;
                }
            }
        }
        boolean onMeituanFeedHome = mtMainSearchBox != null
                && !screen.labels.contains("自取") && !screen.labels.contains("附近商家")
                && !OrderPageRules.isStoreOrDishScreen(screen.labels);
        if (run.platform.equals("meituan") && run.mode == Mode.PROMO_CLAIM && !run.reachedMainHomeForPromo) {
            if (onMeituanFeedHome) {
                run.reachedMainHomeForPromo = true;
                run.searchEntryTapped = true;
                tapSafe(mtMainSearchBox);
                Log.d(DIAGNOSTICS, "meituan MAIN-HOME search box tapped for 11525 text=" + mtMainSearchBox.text);
                return true;
            }
            // If on another bottom tab (e.g. 我的 / 购物车 / 视频) of MainActivity, tap 推荐 to return to Main Home feed!
            Label recTab = screen.uniqueNav("推荐");
            if (recTab != null) {
                tapSafe(recTab);
                Log.d(DIAGNOSTICS, "meituan tapped 推荐 tab to reach main home for 11525");
                return true;
            }
            if (run.backToHomeAttempts++ < 10) {
                performGlobalAction(GLOBAL_ACTION_BACK);
                Log.d(DIAGNOSTICS, "meituan stepping back to MAIN HOME before 11525 attempt=" + run.backToHomeAttempts);
                return true;
            }
            return false;
        }

        // Taobao 188906 must be searched from global search or home, not an in-store search box.
        boolean onTaobaoGlobal = screen.labels.contains("搜宝贝") || screen.labels.contains("我的淘宝")
                || screen.labels.contains("首页");
        boolean insideStorePage = OrderPageRules.isStoreOrDishScreen(screen.labels)
                || screen.labels.contains("请输入商品名") || screen.labels.contains("搜本店");
        if (run.platform.equals("taobao") && run.mode == Mode.PROMO_CLAIM && !run.reachedMainHomeForPromo) {
            if (onTaobaoGlobal && !insideStorePage && !isList(run, screen)
                    && !screen.labels.contains("搜索订单") && !screen.labels.contains("全部订单")) {
                run.reachedMainHomeForPromo = true;
            } else if (run.backToHomeAttempts++ < 7) {
                performGlobalAction(GLOBAL_ACTION_BACK);
                Log.d(DIAGNOSTICS, "taobao stepping back to global home/search before 188906 attempt=" + run.backToHomeAttempts);
                return true;
            } else {
                return false;
            }
        }

        // 0a. On Taobao REPRICE_QUOTE / GO_TO_ORDER, exit 全部订单 / in-store search / 188906 社群福利 promo page cleanly back to native SearchActivity!
        boolean onTaobaoPromoFeed = run.platform.equals("taobao") && run.mode != Mode.PROMO_CLAIM
                && screen.labels.stream().anyMatch(s -> s.contains("社群福利") || s.contains("限量叠加红包")
                        || s.contains("综合排序") || s.contains("红包最大") || s.contains("全店通用"));
        if (run.platform.equals("taobao") && (onTaobaoPromoFeed || isList(run, screen) || screen.labels.contains("搜索订单")
                || screen.labels.contains("全部订单") || screen.labels.contains("请输入商品名"))) {
            if (run.backToHomeAttempts++ < 8) {
                performGlobalAction(GLOBAL_ACTION_BACK);
                Log.d(DIAGNOSTICS, "taobao back-to-search before searching " + run.searchKeyword);
                return true;
            }
        }
        // 0b. On Meituan REPRICE_QUOTE, never search store name inside in-store "请输入商品名" box!
        if (run.platform.equals("meituan") && screen.labels.contains("请输入商品名")) {
            if (run.backToHomeAttempts++ < 6) {
                performGlobalAction(GLOBAL_ACTION_BACK);
                Log.d(DIAGNOSTICS, "meituan exit in-store search before store lookup");
                return true;
            }
        }
        // On Taobao home, switch from 闪购 back to 推荐 so the search bar opens native SearchActivity;
        // inside SearchActivity, select the 闪购 tab before submitting queries.
        if (run.platform.equals("taobao")) {
            boolean onTaobaoHome = screen.labels.contains("我的淘宝") || screen.labels.contains("购物车");
            boolean onNativeSearch = screen.labels.contains("搜宝贝") || screen.firstEditable() != null;
            boolean flashSelected = false;
            for (Label label : screen.nodes) {
                if (OrderPageRules.isTaobaoFlashTabSelected(label.text)) { flashSelected = true; break; }
            }
            if (onTaobaoHome && !onNativeSearch && flashSelected) {
                for (Label label : screen.nodes) {
                    if (label.bounds.top < screen.viewport.height() / 5
                            && ("推荐,未选中".equals(label.text) || "推荐".equals(label.text))) {
                        tapSafe(label);
                        Log.d(DIAGNOSTICS, "taobao switched Welcome tab 闪购->推荐 so 搜索栏 opens native SearchActivity");
                        return true;
                    }
                }
            }
            if (onNativeSearch && !flashSelected) {
                for (Label label : screen.nodes) {
                    if (label.bounds.top < screen.viewport.height() / 4
                            && OrderPageRules.isTaobaoFlashTabUnselected(label.text)) {
                        run.flashTabTapped = true;
                        tapSafe(label);
                        Log.d(DIAGNOSTICS, "taobao selected 闪购 tab inside native SearchActivity before searching " + run.searchKeyword);
                        return true;
                    }
                }
            }
        }
        // 1. If an editable search box is already visible on screen, inject text and tap right-side Search.
        AccessibilityNodeInfo editable = screen.firstEditable();
        if (editable != null) {
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, run.searchKeyword);
            boolean setOk = editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            if (setOk) {
                Label submit = findRightSideSearchSubmit(screen);
                if (submit != null) {
                    run.searchSubmitted = true;
                    run.phaseSince = SystemClock.elapsedRealtime();
                    tapSafe(submit);
                    Log.d(DIAGNOSTICS, run.platform + " assisted-search submitted keyword=" + run.searchKeyword);
                    return true;
                }
                run.searchSubmitted = true;
                run.phaseSince = SystemClock.elapsedRealtime();
                return true;
            }
        }
        // 2. Otherwise tap preferred search box first (e.g. Meituan "xxx 搜索框，点击可搜索" or Taobao 推荐 "搜索栏"), falling back to search trigger.
        if (!run.searchEntryTapped) {
            for (Label label : screen.nodes) {
                if (screen.containsNavTarget(label) && OrderPageRules.isPreferredSearchBox(label.text)) {
                    run.searchEntryTapped = true;
                    tapSafe(label);
                    Log.d(DIAGNOSTICS, run.platform + " assisted-search box tapped text=" + label.text);
                    return true;
                }
            }
            for (Label label : screen.nodes) {
                if (screen.containsNavTarget(label) && OrderPageRules.isSearchEntry(label.text)) {
                    run.searchEntryTapped = true;
                    tapSafe(label);
                    Log.d(DIAGNOSTICS, run.platform + " assisted-search entry tapped text=" + label.text);
                    return true;
                }
            }
        }
        // 3. If neither search box nor search entry is visible (e.g. inside Weex TMSActivity / store / checkout subpage), step Back to home!
        if (!run.searchEntryTapped && run.backToHomeAttempts++ < 10) {
            performGlobalAction(GLOBAL_ACTION_BACK);
            Log.d(DIAGNOSTICS, run.platform + " stepping back to locate search bar attempt=" + run.backToHomeAttempts);
            return true;
        }
        return false;
    }

    private void collectSanitizedScreenLines(Session run, List<String> lines) {
        if (lines == null) return;
        for (String line : lines) {
            String clean = LiveOrderText.sanitizeText(line);
            if (!clean.isEmpty() && clean.length() <= 140 && run.capturedLines.size() < 80) {
                run.capturedLines.add(clean);
            }
        }
    }

    private boolean tapSafe(Label label) {
        if (label == null || OrderPageRules.isForbiddenPaymentAction(label.text)) return false;
        if (label.node != null) {
            if (label.node.isClickable() && label.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
            AccessibilityNodeInfo parent = label.node.getParent();
            for (int depth = 0; parent != null && depth < 3; depth++) {
                if (parent.isClickable() && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true;
                }
                parent = parent.getParent();
            }
        }
        return tap(label);
    }

    private void finishPromo(Session run, String reason, boolean returnToApp) {
        if (session != run) return;
        session = null;
        handler.removeCallbacks(checkScreen);
        PromoCodeCatalog.PromoEntry updated = run.capturedVoucher != null
                ? run.promoEntry.withVoucher(run.capturedVoucher)
                : run.promoEntry;
        if (run.fromPipeline && activePipeline != null) {
            if (updated != null) activePipeline.updatedPromos.add(updated);
            activePipeline.capturedLines.addAll(run.capturedLines);
            advanceOrFinishPipeline(reason, !run.cancelledByUser);
            return;
        }
        pendingResult = new Result("promo", reason,
                run.packageName.equals(TAOBAO) ? "淘宝闪购（淘宝入口）" : "美团",
                Collections.emptyList(), Collections.emptyList(), Collections.emptyMap(),
                updated, updated == null ? Collections.emptyList() : List.of(updated),
                null, Collections.emptyList(),
                new ArrayList<>(run.capturedLines), null);
        if (!returnToApp) return;
        message(reason);
        returnToMainActivity();
    }

    private void finishReprice(Session run, String reason, boolean returnToApp) {
        if (session != run) return;
        session = null;
        handler.removeCallbacks(checkScreen);
        Log.d(DIAGNOSTICS, "finishReprice " + run.platform + " quote=" + (run.bestQuote != null ? run.bestQuote.finalTotalFen : "null") + " reason=" + reason);
        Map<String, String> images = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : run.orderDishImages.entrySet()) {
            images.put("dish:" + e.getKey(), e.getValue());
        }
        if (run.fromPipeline && activePipeline != null) {
            activePipeline.dishImages.putAll(images);
            if (run.bestQuote != null) activePipeline.liveQuotes.add(run.bestQuote);
            activePipeline.capturedLines.addAll(run.capturedLines);
            advanceOrFinishPipeline(reason, !run.cancelledByUser);
            return;
        }
        pendingResult = new Result("reprice", reason,
                run.packageName.equals(TAOBAO) ? "淘宝闪购（淘宝入口）" : "美团",
                Collections.emptyList(), Collections.emptyList(), images,
                null, Collections.emptyList(),
                run.bestQuote, run.bestQuote == null ? Collections.emptyList() : List.of(run.bestQuote),
                new ArrayList<>(run.capturedLines), null);
        if (!returnToApp) return;
        message(reason);
        returnToMainActivity();
    }

    private void returnToMainActivity() {
        Intent intent = buildReturnToMainIntent();
        try { startActivity(intent); }
        catch (RuntimeException error) { message("操作已结束，请回饭价簿查看结果。"); }
        handler.postDelayed(() -> {
            if (session != null) return;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            String active = root == null || root.getPackageName() == null ? "" : root.getPackageName().toString();
            if (!getPackageName().equals(active)) {
                try { startActivity(buildReturnToMainIntent()); } catch (RuntimeException ignored) { }
            }
        }, 750);
        handler.postDelayed(() -> {
            if (session != null) return;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            String active = root == null || root.getPackageName() == null ? "" : root.getPackageName().toString();
            if (!getPackageName().equals(active)) {
                showSwitchOverlayPill("饭价簿 · 比价已完成，点此查看结果", getPackageName());
            }
        }, 1_650);
    }

    private void saveDetail(Session run) {
        List<String> lines = new ArrayList<>(run.detail);
        List<String> idSource = new ArrayList<>(lines);
        idSource.addAll(run.receiptLines);
        String id = LiveOrderText.orderId(idSource);
        if (!id.isEmpty() && !run.ids.add(digest(id))) return;
        String data = LiveOrderText.fromLiveDetail(run.platform, lines, run.anchorTime, run.receiptLines);
        if (!data.isBlank() && data.indexOf('\n') >= 0) {
            int recordIndex = run.records.size();
            run.records.add(data);
            if (!run.orderDishImages.isEmpty()) {
                String firstPath = run.orderDishImages.values().iterator().next();
                run.allDishImages.put("record:" + recordIndex, firstPath);
                for (Map.Entry<String, String> entry : run.orderDishImages.entrySet()) {
                    run.allDishImages.put("dish:" + entry.getKey(), entry.getValue());
                }
            }
        } else saveListSummary(run);
    }

    private void saveListSummary(Session run) {
        if (run.listFields.isEmpty()) return;
        String summary = LiveOrderText.fromDetail(run.platform, run.listFields, "");
        if (!summary.contains("\n订单实付：") && !summary.contains("\n菜名：") && !summary.contains("\n日期：")) return;
        run.records.add(summary);
        run.listSummaries++;
    }

    private void leaveDetail(Session run, long now) {
        run.detail.clear();
        run.detailPages.clear();
        run.receiptLines.clear();
        run.orderDishImages.clear();
        run.listFields = List.of();
        run.expanded.clear();
        run.detailWindow = -1;
        run.visualWindow = -1;
        run.visualStartAttempts = 0;
        run.visualPriceScansRemaining = 0;
        run.amountsOpened = false;
        run.amountsAttempted = false;
        run.meituanThumbAttempted = false;
        run.meituanOcrAttempts = 0;
        run.visualBreakdownBefore = Set.of();
        run.windowClass = "";
        if (performGlobalAction(GLOBAL_ACTION_BACK)) enter(run, Phase.RETURN_LIST, now, 1_050);
        else finish("无法自动返回订单列表", true);
    }

    private void enter(Session run, Phase phase, long now, long delay) {
        run.phase = phase;
        run.phaseSince = now;
        Log.d(DIAGNOSTICS, run.platform + " phase=" + phase + " visited=" + run.attempted + " records=" + run.records.size());
        schedule(delay);
    }

    private Rect activeWindowBounds(int windowId) {
        Rect bounds = new Rect();
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getId() == windowId && window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                window.getBoundsInScreen(bounds);
                break;
            }
        }
        return bounds;
    }

    private boolean tap(Label label) {
        Path path = new Path();
        path.moveTo(label.bounds.centerX(), label.bounds.centerY());
        return dispatch(path, 70);
    }

    private boolean scrollDetail(Screen screen) {
        return scrollDetail(screen.viewport, .77f, .39f);
    }

    private boolean scrollDetail(Rect space, float from, float to) {
        if (space.height() < 300 || space.width() < 100) return false;
        Path path = new Path();
        path.moveTo(space.centerX(), space.top + space.height() * from);
        path.lineTo(space.centerX(), space.top + space.height() * to);
        return dispatch(path, 460);
    }

    private boolean scrollList(Screen screen, int attempt) {
        Rect space = screen.viewport;
        if (space.height() < 300 || space.width() < 100) return false;
        float x = space.left + space.width() * (attempt == 2 ? 0.34f : 0.5f);
        Path path = new Path();
        path.moveTo(x, space.top + space.height() * 0.80f);
        path.lineTo(x, space.top + space.height() * (attempt == 2 ? 0.28f : 0.34f));
        return dispatch(path, attempt == 2 ? 620 : 460);
    }

    private boolean dispatch(Path path, long duration) {
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, duration)).build();
        return dispatchGesture(gesture, null, handler);
    }

    private void finish(String reason, boolean returnToApp) {
        Session run = session;
        if (run == null) return;
        if (run.mode == Mode.INSPECT_CHECKOUT) {
            finishInspectCheckout(run, reason, run.inspectedBaseline != null);
            return;
        }
        if (run.mode == Mode.PROMO_CLAIM) {
            finishPromo(run, reason, returnToApp);
            return;
        }
        if (run.mode == Mode.GO_TO_ORDER) {
            finishGoToOrder(run, reason);
            return;
        }
        if (run.mode == Mode.REPRICE_QUOTE) {
            finishReprice(run, reason, returnToApp);
            return;
        }
        if (run.phase == Phase.READ_VISUAL && !run.detail.isEmpty()) saveDetail(run);
        session = null;
        handler.removeCallbacks(checkScreen);
        String sourceLabel = run.packageName.equals(TAOBAO) ? "淘宝闪购（淘宝入口）" : "美团";
        String status = reason + "。已查看 " + run.attempted + " 条，导入 " + run.records.size() + " 单。";
        if (run.listSummaries > 0) status += "其中 " + run.listSummaries + " 单只读到列表字段。";
        Log.d(DIAGNOSTICS, "finish " + run.platform + " visited=" + run.attempted + " records=" + run.records.size()
                + " list-only=" + run.listSummaries + " price-details=" + run.ordersWithAmounts
                + " dish-images=" + run.allDishImages.size() + " reason=" + reason);
        Log.d(DIAGNOSTICS, run.platform + " fields: dates=" + countField(run.records, "\n日期：")
                + " order-ids=" + countField(run.records, "\n订单号：") + " order-totals=" + countField(run.records, "\n订单实付：")
                + " dishes=" + countField(run.records, "\n菜名：") + " item-paid=" + countField(run.records, " 单品实付：")
                + " item-detail-price=" + countField(run.records, " 明细价：") + " package-options=" + countField(run.records, "\n套餐选菜："));
        run.detail.clear();
        if (run.fromPipeline && activePipeline != null) {
            int offset = activePipeline.records.size();
            for (int i = 0; i < run.records.size(); i++) {
                String rec = run.records.get(i);
                activePipeline.records.add(rec);
                activePipeline.recordSources.add(sourceLabel);
                harvestOrderTarget(activePipeline, rec);
                String recImg = run.allDishImages.get("record:" + i);
                if (recImg != null && !recImg.isEmpty()) {
                    activePipeline.dishImages.put("record:" + (offset + i), recImg);
                }
            }
            for (Map.Entry<String, String> e : run.allDishImages.entrySet()) {
                if (e.getKey().startsWith("dish:")) activePipeline.dishImages.put(e.getKey(), e.getValue());
            }
            advanceOrFinishPipeline(status, !run.cancelledByUser);
            return;
        }
        List<String> sources = new ArrayList<>();
        for (int i = 0; i < run.records.size(); i++) sources.add(sourceLabel);
        pendingResult = new Result("orders", status, sourceLabel,
                run.records, sources, run.allDishImages,
                null, Collections.emptyList(),
                null, Collections.emptyList(), Collections.emptyList(), null);
        if (!returnToApp) return;
        message("已导入 " + run.records.size() + " 单。请回到饭价簿查看比价结果。");
        returnToMainActivity();
    }

    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    private static int countField(List<String> records, String field) {
        int count = 0;
        for (String record : records) if (record.contains(field)) count++;
        return count;
    }

    private static String digest(String input) {
        try {
            return java.util.Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private enum Mode { IMPORT_ORDERS, PROMO_CLAIM, REPRICE_QUOTE, INSPECT_CHECKOUT, GO_TO_ORDER }

    private enum Phase { FIND_LIST, OPEN_DETAIL, READ_DETAIL, READ_VISUAL, OPEN_AMOUNTS, READ_AMOUNTS, RETURN_DETAIL, RETURN_LIST, PAGE }

    private static final class Session {
        final Mode mode;
        String packageName, platform;
        final int limit;
        final boolean currentOrderOnly;
        final boolean allowImageReading;
        final long started = SystemClock.elapsedRealtime();
        final Set<String> navigation = new HashSet<>(), triedAnchors = new HashSet<>(), ids = new HashSet<>();
        final Set<String> expanded = new HashSet<>(), detailPages = new HashSet<>();
        final Set<String> receiptLines = new LinkedHashSet<>();
        final Set<String> capturedLines = new LinkedHashSet<>();
        final List<String> checkoutMergedLines = new ArrayList<>();
        final Set<String> checkoutMergedFields = new LinkedHashSet<>();
        final List<String> detail = new ArrayList<>(), records = new ArrayList<>();
        final Map<String, String> orderDishImages = new LinkedHashMap<>();
        final Map<String, String> allDishImages = new LinkedHashMap<>();
        List<String> listFields = List.of();
        List<String> claimedPromoCodes = List.of();
        Set<String> visualBreakdownBefore = Set.of();
        String windowClass = "", anchorTime = "", lastListView = "", amountsBeforeTap = "";
        String targetMerchant = "", targetDish = "", searchKeyword = "", inspectMerchant = "", inspectDish = "";
        boolean inspectHasTotal;
        long targetBaseFen;
        PromoCodeCatalog.PromoEntry promoEntry;
        PromoCodeCatalog.ClaimedVoucher capturedVoucher;
        LivePriceQuoteParser.PlatformQuote bestQuote;
        CheckoutBaseline inspectedBaseline;
        Phase phase = Phase.FIND_LIST;
        long phaseSince = started, leftTargetAt;
        int attempted, detailMoves, pageMoves, unchangedListMoves, listSummaries, detailWindow = -1, listWindow = -1;
        int amountsWindow = -1, amountsMoves, ordersWithAmounts;
        int visualWindow = -1, visualStartAttempts, visualPriceScansRemaining;
        int promoOcrAttempts, repriceStoreOcrAttempts, backToHomeAttempts, inspectOcrAttempts, repriceCheckoutOcrAttempts;
        int lastSearchWindowId = -1, meituanOcrAttempts;
        boolean visualPending, meituanThumbAttempted, fromPipeline, cancelledByUser, systemDialogNoted;
        boolean prompted, storePrompted, targetSeen, amountsAttempted, amountsOpened;
        boolean searchEntryTapped, searchSubmitted, promoClaimTapped, promoInPageSearchTapped, promoInPageStoreSearched, repriceCheckoutOcrDone, flashTabTapped;
        boolean matchedCardTapped, storeConfirmed;
        int storeCardTaps, suggestionTaps, dishInputAttempts;
        int checkoutAttempts, orderScans, receivingTaps, flashOrderTaps;
        long checkoutTapAt, orderTapAt, mtListSince;
        int mtResumeChecks;
        boolean existingCart;
        boolean dishFieldSeen, pastePrompted;

        void leaveStore() {
            storeConfirmed = matchedCardTapped = false;
            inStoreSearchTapped = inStoreDishSearched = dishFieldSeen = pastePrompted = false;
            dishInputAttempts = 0;
            repriceAddTapped = repriceSpecConfirmed = repriceCheckoutTapped = false;
            existingCart = false;
            checkoutAttempts = 0;
        }
        boolean inStoreSearchTapped, inStoreDishSearched, inspectCardScrolled, reachedMainHomeForPromo, taobaoSearchBarFocused;
        boolean repriceAddTapped, repriceSpecConfirmed, repriceCheckoutTapped, repriceCheckoutCardScrolled;

        Session(Mode mode, String packageName, int limit, boolean currentOrderOnly, boolean allowImageReading) {
            this.mode = mode;
            this.packageName = packageName;
            this.platform = OrderPageRules.platform(packageName);
            this.limit = limit;
            this.currentOrderOnly = currentOrderOnly;
            this.allowImageReading = allowImageReading;
        }
    }

    private static final class Label {
        final String text;
        final Rect bounds;
        final AccessibilityNodeInfo node;

        Label(String text, Rect bounds, AccessibilityNodeInfo node) {
            this.text = text; this.bounds = bounds; this.node = node;
        }
    }

    private static final class Screen {
        final List<Label> nodes = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        final List<AccessibilityNodeInfo> scrollContainers = new ArrayList<>();
        final List<AccessibilityNodeInfo> editables = new ArrayList<>();
        final Rect viewport = new Rect();
        final int windowId;

        Screen(AccessibilityNodeInfo root) {
            windowId = root.getWindowId();
            root.getBoundsInScreen(viewport);
            read(root, 0);
            nodes.sort(Comparator.comparingInt((Label label) -> label.bounds.top).thenComparingInt(label -> label.bounds.left));
            for (Label entry : nodes) {
                labels.add(entry.text);
                if (TaobaoOrderNavigation.flash(entry.text) && entry.node.isSelected()
                        && entry.bounds.top < viewport.top + viewport.height() * .195) labels.add("闪购已选中");
            }
        }

        private void read(AccessibilityNodeInfo node, int depth) {
            if (node == null || depth > 36 || nodes.size() >= 900) return;
            if (node.isVisibleToUser()) {
                Rect bounds = new Rect();
                node.getBoundsInScreen(bounds);
                if (!bounds.isEmpty()) {
                    if (node.isEditable() && bounds.top < viewport.top + viewport.height() / 2) {
                        editables.add(node);
                    }
                    if (node.isScrollable() && bounds.height() > viewport.height() / 3
                            && bounds.width() > viewport.width() / 2) scrollContainers.add(node);
                    String text = value(node.getText());
                    String description = value(node.getContentDescription());
                    if (!text.isEmpty()) nodes.add(new Label(text, bounds, node));
                    if (!description.isEmpty() && !description.equals(text)) nodes.add(new Label(description, bounds, node));
                    String state = value(node.getStateDescription());
                    if (!state.isEmpty() && OrderPageRules.isPriceDetails(text)) {
                        nodes.add(new Label(text + " " + state, bounds, node));
                    }
                }
            }
            for (int i = 0; i < node.getChildCount(); i++) read(node.getChild(i), depth + 1);
        }

        AccessibilityNodeInfo firstEditable() {
            return editables.isEmpty() ? null : editables.get(0);
        }

        private static String value(CharSequence value) {
            if (value == null) return "";
            String text = value.toString().strip();
            return text.length() <= 380 ? text : "";
        }

        Label unique(String value) {
            return findUnique(value, false);
        }

        Label uniqueNav(String value) {
            return findUnique(value, true);
        }

        private Label findUnique(String value, boolean allowBottomTabs) {
            Label found = null;
            for (Label label : nodes) {
                boolean inside = allowBottomTabs ? containsNavTarget(label) : containsAnchor(label);
                if (!label.text.equals(value) || !inside) continue;
                if (found == null) found = label;
                else {
                    if (!Rect.intersects(found.bounds, label.bounds)) return null;
                    if (label.bounds.width() * label.bounds.height() < found.bounds.width() * found.bounds.height()) found = label;
                }
            }
            return found;
        }

        boolean containsAnchor(Label label) {
            int y = label.bounds.centerY();
            return viewport.contains(label.bounds.centerX(), y) && y > viewport.top + 45 && y < viewport.bottom - 70;
        }

        boolean containsNavTarget(Label label) {
            int y = label.bounds.centerY();
            return viewport.contains(label.bounds.centerX(), y) && y > viewport.top + 24 && y < viewport.bottom - 4;
        }

        Label priceDetails() {
            Label found = null;
            for (Label label : nodes) {
                if (!containsAnchor(label) || !OrderPageRules.isPriceDetails(label.text)) continue;
                if (found == null) found = label;
                else if (!Rect.intersects(found.bounds, label.bounds)) return null;
                else if (label.node.isClickable() && !found.node.isClickable()) found = label;
            }
            return found;
        }

        boolean amountsAlreadyExpanded() {
            for (Label label : nodes) {
                if (OrderPageRules.isExpandedPriceDetails(label.text)) return true;
                if (OrderPageRules.isPriceDetails(label.text)
                        && label.node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE)) return true;
            }
            return false;
        }

        List<ReceiptRows.Label> positioned() {
            List<ReceiptRows.Label> positioned = new ArrayList<>();
            for (Label label : nodes) {
                Rect b = label.bounds;
                positioned.add(new ReceiptRows.Label(label.text, b.left - viewport.left, b.top - viewport.top,
                        b.right - viewport.left, b.bottom - viewport.top));
            }
            return positioned;
        }

        List<String> receiptFields() {
            return ReceiptRows.enrich(positioned(), viewport.width());
        }

        List<String> orderRow(List<Label> anchors, int index) {
            int y = anchors.get(index).bounds.centerY();
            int next = index + 1 < anchors.size() ? anchors.get(index + 1).bounds.centerY() : viewport.bottom - 65;
            List<String> fields = new ArrayList<>();
            for (Label label : nodes) {
                int center = label.bounds.centerY();
                if (center < y - 40 || center >= next - 32 || label.text.length() < 2) continue;
                if (!fields.contains(label.text)) fields.add(label.text);
            }
            return fields;
        }

        boolean scrollListForward(List<Label> anchors) {
            if (anchors.isEmpty()) return false;
            Rect bounds = new Rect();
            for (int i = scrollContainers.size() - 1; i >= 0; i--) {
                AccessibilityNodeInfo node = scrollContainers.get(i);
                node.getBoundsInScreen(bounds);
                boolean containsRows = true;
                for (Label label : anchors) {
                    if (!bounds.contains(label.bounds.centerX(), label.bounds.centerY())) containsRows = false;
                }
                if (containsRows && node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true;
            }
            return false;
        }

        String listFingerprint(String platform) {
            StringBuilder visibleRows = new StringBuilder();
            for (Label label : nodes) {
                if (OrderPageRules.isListAnchor(platform, label.text)) {
                    visibleRows.append(label.text).append('@').append(label.bounds.centerY() / 80).append('\n');
                }
            }
            return visibleRows.length() == 0 ? fingerprint() : digest(visibleRows.toString());
        }

        String fingerprint() { return digest(String.join("\n", labels)); }
    }
}
