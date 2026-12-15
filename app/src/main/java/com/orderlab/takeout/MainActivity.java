package com.orderlab.takeout;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Main activity with two tabs:
 * - "历史订单": circular 「省」 button to import history and compare prices.
 * - "当前订单": circular 「比」 button to inspect the active checkout screen and compare across platforms.
 * Also provides store search over saved comparison records and a 「去下单」 shortcut.
 */
public final class MainActivity extends Activity {
    private static final int MODE_HISTORY = 0;
    private static final int MODE_CURRENT_CHECKOUT = 1;

    private static final int MT_YELLOW = 0xFFFFD100;
    private static final int MT_YELLOW_DARK = 0xFFFFB800;
    private static final int MT_YELLOW_SOFT = 0xFFFFF7CC;
    private static final int MT_YELLOW_INK = 0xFF6B4800;
    private static final int MT_BG = 0xFFF5F6F7;
    private static final int MT_CARD = 0xFFFFFFFF;
    private static final int MT_INK = 0xFF222222;
    private static final int MT_SUB = 0xFF666666;
    private static final int MT_MUTED = 0xFF999999;
    private static final int MT_RED = 0xFFFF4D29;
    private static final int MT_RED_SOFT = 0xFFFFEFEA;
    private static final int MT_DIVIDER = 0xFFF0F1F2;

    private static final int MAX_CAPTURES = 120;
    private static final int MAX_LIVE_RECORD_CHARS = 50_000;

    private LocalOrderStore.AppState appState;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private int activeMode = MODE_HISTORY;
    private String searchQuery = "";
    private LinearLayout heroCard;
    private EditText searchInput;
    private TextView clearSearchButton;
    private TextView actionButton;
    private TextView statusLabel;
    private LinearLayout cardsContainer;
    private boolean resumed;
    private boolean awaitingAccessibilitySettings;
    private String lastNotice = "";

    private final Runnable livePoll = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            boolean updated = consumeLiveResult();
            if (!updated) refreshHeroState();
            if (LiveOrderImport.isRunning()) mainHandler.postDelayed(this, 700);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        appState = LocalOrderStore.load(this);
        if (savedInstanceState != null) {
            activeMode = savedInstanceState.getInt("active_mode", MODE_HISTORY);
            searchQuery = savedInstanceState.getString("search_query", "");
        }
        renderScreen();
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        outState.putInt("active_mode", activeMode);
        outState.putString("search_query", searchQuery);
        super.onSaveInstanceState(outState);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        tryLaunchBouncePackage();
    }

    private boolean tryLaunchBouncePackage() {
        String bouncePkg = LiveOrderImport.consumePendingBouncePackage();
        if (!bouncePkg.isEmpty() && LiveOrderImport.isRunning()) {
            Intent launch = getPackageManager().getLaunchIntentForPackage(bouncePkg);
            if (launch != null) {
                try {
                    startActivity(launch);
                    return true;
                } catch (RuntimeException ignored) { }
            }
        }
        return false;
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (!LiveOrderImport.isRunning()) LiveOrderImport.clearOverlayPill();
        if (tryLaunchBouncePackage()) return;

        boolean received = consumeLiveResult();
        if (awaitingAccessibilitySettings) {
            awaitingAccessibilitySettings = false;
            lastNotice = LiveOrderImport.isEnabled(this)
                    ? "权限已开启，点击按钮即可开始比价"
                    : "请先在系统设置开启「饭价簿」无障碍服务";
            renderScreen();
        } else if (!received) {
            refreshHeroState();
        }
        mainHandler.removeCallbacks(livePoll);
        if (LiveOrderImport.isRunning()) mainHandler.postDelayed(livePoll, 700);
    }

    @Override protected void onPause() {
        resumed = false;
        mainHandler.removeCallbacks(livePoll);
        super.onPause();
    }

    @Override protected void onDestroy() {
        mainHandler.removeCallbacks(livePoll);
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable gradient(int startColor, int endColor, int bottomRadiusDp) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{startColor, endColor});
        float r = dp(bottomRadiusDp);
        d.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
        return d;
    }

    private GradientDrawable circleGradient(int startColor, int endColor, int strokeColor, int strokeDp) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{startColor, endColor});
        d.setShape(GradientDrawable.OVAL);
        if (strokeDp > 0) d.setStroke(dp(strokeDp), strokeColor);
        return d;
    }

    private TextView label(String text, float sizeSp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return tv;
    }

    private TextView pill(String text, int bgColor, int fgColor) {
        TextView tv = label(text, 11f, fgColor, true);
        tv.setIncludeFontPadding(false);
        tv.setPadding(dp(8), dp(4), dp(8), dp(4));
        tv.setBackground(rounded(bgColor, 6));
        return tv;
    }

    private void renderScreen() {
        getWindow().setStatusBarColor(MT_YELLOW);
        getWindow().setNavigationBarColor(MT_BG);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(MT_BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(root, new ScrollView.LayoutParams(-1, -2));

        // 1. Meituan yellow header: brand title + store search bar + 2-mode tabs ("历史订单" | "当前订单")
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        // Keep initial focus on the TOP header so EditText neither pops the keyboard nor scrolls the page down!
        header.setFocusable(true);
        header.setFocusableInTouchMode(true);
        header.setBackground(gradient(MT_YELLOW, 0xFFFFDC33, 24));
        header.setPadding(dp(18), dp(14), dp(18), dp(50));
        header.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout());
            view.setPadding(dp(18), bars.top + dp(12), dp(18), dp(50));
            return insets;
        });

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView brand = label("饭价簿", 23f, MT_INK, true);
        titleRow.addView(brand, new LinearLayout.LayoutParams(0, -2, 1f));
        header.addView(titleRow);

        // Meituan-style rounded white search bar for searching store comparison history
        LinearLayout searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setBackground(rounded(MT_CARD, 20));
        searchBar.setPadding(dp(13), 0, dp(10), 0);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(-1, dp(40));
        sbLp.topMargin = dp(12);

        TextView searchIcon = label("🔍", 13.5f, MT_MUTED, false);
        searchIcon.setPadding(0, 0, dp(6), 0);
        searchBar.addView(searchIcon);

        searchInput = new EditText(this);
        searchInput.setBackground(null);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(13.5f);
        searchInput.setTextColor(MT_INK);
        searchInput.setHintTextColor(MT_MUTED);
        searchInput.setHint("搜索店名查看历史比价结果");
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setPadding(0, dp(6), dp(6), dp(6));
        if (!searchQuery.isEmpty()) {
            searchInput.setText(searchQuery);
            searchInput.setSelection(searchQuery.length());
        }
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard(v);
                return true;
            }
            return false;
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                String next = s == null ? "" : s.toString().trim();
                if (next.equals(searchQuery)) return;
                searchQuery = next;
                updateSearchChrome();
                renderCards();
            }
        });
        searchBar.addView(searchInput, new LinearLayout.LayoutParams(0, -1, 1f));

        clearSearchButton = label("✕", 13f, MT_MUTED, true);
        clearSearchButton.setGravity(Gravity.CENTER);
        clearSearchButton.setPadding(dp(8), dp(6), dp(6), dp(6));
        clearSearchButton.setOnClickListener(v -> {
            searchQuery = "";
            if (searchInput != null) searchInput.setText("");
            hideKeyboard(v);
            updateSearchChrome();
            renderCards();
        });
        searchBar.addView(clearSearchButton);
        header.addView(searchBar, sbLp);

        // Clean 2-mode segmented pill bar ("历史订单" | "当前订单")
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
        tabs.setBackground(rounded(0x33000000, 22));
        LinearLayout.LayoutParams tabsLp = new LinearLayout.LayoutParams(-1, dp(40));
        tabsLp.topMargin = dp(10);
        tabs.addView(buildModeTab("历史订单", MODE_HISTORY), new LinearLayout.LayoutParams(0, -1, 1f));
        tabs.addView(buildModeTab("当前订单", MODE_CURRENT_CHECKOUT), new LinearLayout.LayoutParams(0, -1, 1f));
        header.addView(tabs, tabsLp);

        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // 2. Floating hero card with ONE dead-center circular button (「省」 or 「比」)
        heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setGravity(Gravity.CENTER_HORIZONTAL);
        heroCard.setBackground(rounded(MT_CARD, 18));
        heroCard.setElevation(dp(4));
        heroCard.setPadding(dp(20), dp(22), dp(20), dp(20));
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(-1, -2);
        heroLp.setMargins(dp(16), -dp(34), dp(16), dp(12));
        root.addView(heroCard, heroLp);

        // Single dead-center circular TextView button (mathematically centered horizontally & vertically)
        actionButton = new TextView(this);
        actionButton.setGravity(Gravity.CENTER);
        actionButton.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        actionButton.setIncludeFontPadding(true);
        actionButton.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        actionButton.setTextSize(40f);
        actionButton.setPadding(0, 0, 0, 0);
        actionButton.setElevation(dp(6));
        actionButton.setOnClickListener(v -> onMainButtonClick());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(dp(110), dp(110));
        btnLp.gravity = Gravity.CENTER_HORIZONTAL;
        heroCard.addView(actionButton, btnLp);

        statusLabel = label("", 13f, MT_SUB, false);
        statusLabel.setGravity(Gravity.CENTER);
        statusLabel.setLineSpacing(dp(3), 1.1f);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.topMargin = dp(14);
        heroCard.addView(statusLabel, stLp);

        // 3. Result cards directly below
        cardsContainer = new LinearLayout(this);
        cardsContainer.setOrientation(LinearLayout.VERTICAL);
        cardsContainer.setPadding(dp(16), dp(2), dp(16), dp(28));
        root.addView(cardsContainer, new LinearLayout.LayoutParams(-1, -2));

        setContentView(scroll);
        scroll.requestApplyInsets();
        header.requestFocus();
        scroll.post(() -> scroll.scrollTo(0, 0));

        updateSearchChrome();
        renderCards();
        refreshHeroState();
    }

    private void updateSearchChrome() {
        boolean searching = !searchQuery.isEmpty();
        if (clearSearchButton != null) {
            clearSearchButton.setVisibility(searching ? View.VISIBLE : View.GONE);
        }
        if (heroCard != null) {
            heroCard.setVisibility(searching ? View.GONE : View.VISIBLE);
        }
        if (cardsContainer != null) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) cardsContainer.getLayoutParams();
            if (lp != null) {
                lp.topMargin = searching ? -dp(26) : 0;
                cardsContainer.setLayoutParams(lp);
            }
        }
    }

    private void hideKeyboard(View view) {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null && view != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    private TextView buildModeTab(String title, int mode) {
        boolean selected = activeMode == mode;
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
        tv.setTextColor(selected ? MT_INK : 0xFF4A3A00);
        tv.setGravity(Gravity.CENTER);
        tv.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        if (selected) tv.setBackground(rounded(MT_CARD, 19));
        tv.setOnClickListener(v -> {
            if (activeMode == mode && searchQuery.isEmpty()) return;
            activeMode = mode;
            searchQuery = "";
            lastNotice = "";
            renderScreen();
        });
        return tv;
    }

    private void refreshHeroState() {
        if (actionButton == null || statusLabel == null) return;
        boolean running = LiveOrderImport.isRunning();
        if (running) {
            actionButton.setBackground(circleGradient(0xFFFF6B4A, MT_RED, MT_RED_SOFT, 5));
            actionButton.setText("停");
            actionButton.setTextColor(Color.WHITE);
            String stage = LiveOrderImport.currentStageLabel();
            statusLabel.setText(stage.isEmpty() ? "正在自动比价… 点击停止" : stage + "（点「停」可随时结束）");
            statusLabel.setTextColor(MT_RED);
            return;
        }
        actionButton.setBackground(circleGradient(MT_YELLOW, MT_YELLOW_DARK, MT_YELLOW_SOFT, 6));
        actionButton.setText(activeMode == MODE_CURRENT_CHECKOUT ? "比" : "省");
        actionButton.setTextColor(MT_INK);

        if (activeMode == MODE_CURRENT_CHECKOUT) {
            PriceCompareEngine.ComparisonCard card = computeCurrentCheckoutCard();
            if (card != null && card.foundBetterDeal) {
                statusLabel.setText("当前订单 · 预计省 " + formatMoney(card.savingsFen));
                statusLabel.setTextColor(MT_RED);
            } else if (!lastNotice.isEmpty()) {
                statusLabel.setText(lastNotice);
                statusLabel.setTextColor(MT_SUB);
            } else if (card != null) {
                statusLabel.setText("已对比当前订单 · 点「比」重新检测当前结算页");
                statusLabel.setTextColor(MT_SUB);
            } else {
                statusLabel.setText("停在美团/淘宝闪购结算页后，点「比」核对双平台优惠");
                statusLabel.setTextColor(MT_SUB);
            }
            return;
        }

        List<PriceCompareEngine.ComparisonCard> cards = computeDisplayHistoryCards();
        int betterCount = 0;
        long maxSave = 0L;
        for (PriceCompareEngine.ComparisonCard c : cards) {
            if (c.foundBetterDeal) {
                betterCount++;
                if (c.savingsFen > maxSave) maxSave = c.savingsFen;
            }
        }
        if (betterCount > 0) {
            statusLabel.setText("发现 " + betterCount + " 单更优惠 · 最高预计省 " + formatMoney(maxSave));
            statusLabel.setTextColor(MT_RED);
        } else if (!lastNotice.isEmpty()) {
            statusLabel.setText(lastNotice);
            statusLabel.setTextColor(MT_SUB);
        } else if (!cards.isEmpty()) {
            statusLabel.setText("已展示 " + cards.size() + " 单历史比价 · 点「省」刷新双平台实测");
            statusLabel.setTextColor(MT_SUB);
        } else {
            statusLabel.setText("点一下「省」，自动读取历史订单并核对双平台优惠");
            statusLabel.setTextColor(MT_SUB);
        }
    }

    private void renderCards() {
        if (cardsContainer == null) return;
        cardsContainer.removeAllViews();

        if (!searchQuery.isEmpty()) {
            List<PriceCompareEngine.ComparisonCard> matches = PriceCompareEngine.searchCards(
                    computeAllSearchableCards(), searchQuery);
            LinearLayout banner = new LinearLayout(this);
            banner.setOrientation(LinearLayout.HORIZONTAL);
            banner.setGravity(Gravity.CENTER_VERTICAL);
            banner.setBackground(rounded(MT_CARD, 12));
            banner.setElevation(dp(2));
            banner.setPadding(dp(14), dp(11), dp(14), dp(11));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-1, -2);
            bLp.bottomMargin = dp(10);
            String title = matches.isEmpty()
                    ? "未找到「" + searchQuery + "」的历史比价结果"
                    : "「" + searchQuery + "」历史比价结果（共 " + matches.size() + " 条）";
            banner.addView(label(title, 13f, matches.isEmpty() ? MT_SUB : MT_INK, true));
            cardsContainer.addView(banner, bLp);

            if (matches.isEmpty()) {
                TextView hint = label("先在「历史订单」或「当前订单」完成比价后，即可按店名随时回查。", 12.5f, MT_MUTED, false);
                hint.setGravity(Gravity.CENTER);
                hint.setPadding(dp(12), dp(18), dp(12), dp(18));
                cardsContainer.addView(hint, new LinearLayout.LayoutParams(-1, -2));
                return;
            }
            for (PriceCompareEngine.ComparisonCard card : matches) {
                cardsContainer.addView(buildMeituanResultCard(card, false));
            }
            return;
        }

        if (activeMode == MODE_CURRENT_CHECKOUT) {
            PriceCompareEngine.ComparisonCard card = computeCurrentCheckoutCard();
            if (card != null) {
                cardsContainer.addView(buildMeituanResultCard(card, true));
            }
            return;
        }
        List<PriceCompareEngine.ComparisonCard> cards = computeDisplayHistoryCards();
        for (PriceCompareEngine.ComparisonCard card : cards) {
            cardsContainer.addView(buildMeituanResultCard(card, false));
        }
    }

    private View buildMeituanResultCard(PriceCompareEngine.ComparisonCard card, boolean isCurrentCheckout) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(MT_CARD, 14));
        box.setElevation(dp(2));
        box.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(-1, -2);
        boxLp.bottomMargin = dp(10);
        box.setLayoutParams(boxLp);

        if (isCurrentCheckout) {
            LinearLayout topBanner = new LinearLayout(this);
            topBanner.setOrientation(LinearLayout.HORIZONTAL);
            topBanner.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(-1, -2);
            tbLp.bottomMargin = dp(10);
            if (card.foundBetterDeal) {
                topBanner.addView(pill("比当前结算页更省 " + formatMoney(card.savingsFen), MT_RED_SOFT, MT_RED));
            } else {
                topBanner.addView(pill("当前订单 · " + shortPlatform(card.originalPlatform), MT_YELLOW_SOFT, MT_YELLOW_INK));
            }
            box.addView(topBanner, tbLp);
        }

        // Main row: [第一张餐品图] | [菜品名称 + 店名 + 最优总价格]
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(row, new LinearLayout.LayoutParams(-1, -2));

        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setClipToOutline(true);
        img.setBackground(rounded(MT_DIVIDER, 10));
        Bitmap bmp = DishImageStore.loadBitmap(this, card.dishImagePath);
        if (bmp == null) bmp = DishImageStore.createPlaceholderBitmap(card.dishName, card.merchant);
        img.setImageBitmap(bmp);
        LinearLayout.LayoutParams imgLp = new LinearLayout.LayoutParams(dp(90), dp(90));
        imgLp.rightMargin = dp(12);
        row.addView(img, imgLp);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView dishTv = label(card.dishName, 16f, MT_INK, true);
        dishTv.setMaxLines(2);
        dishTv.setEllipsize(TextUtils.TruncateAt.END);
        dishTv.setLineSpacing(dp(2), 1.05f);
        info.addView(dishTv);

        LinearLayout storeRow = new LinearLayout(this);
        storeRow.setOrientation(LinearLayout.HORIZONTAL);
        storeRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(-1, -2);
        srLp.topMargin = dp(6);
        storeRow.addView(pill("店", MT_YELLOW_SOFT, MT_YELLOW_INK));
        TextView storeTv = label("  " + card.merchant, 13f, MT_SUB, false);
        storeTv.setSingleLine(true);
        storeTv.setEllipsize(TextUtils.TruncateAt.END);
        storeRow.addView(storeTv, new LinearLayout.LayoutParams(0, -2, 1f));
        info.addView(storeRow, srLp);

        LinearLayout priceRow = new LinearLayout(this);
        priceRow.setOrientation(LinearLayout.HORIZONTAL);
        priceRow.setGravity(Gravity.BOTTOM);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(-1, -2);
        prLp.topMargin = dp(10);

        if (card.bestTotalFen != null) {
            priceRow.addView(label("¥", 14f, MT_RED, true));
            priceRow.addView(label(formatNumber(card.bestTotalFen), 23f, MT_RED, true));
        } else {
            priceRow.addView(label("待重算", 17f, MT_MUTED, true));
        }

        if (card.foundBetterDeal && card.originalTotalFen != null) {
            TextView origTv = label("  " + formatMoney(card.originalTotalFen), 12f, MT_MUTED, false);
            origTv.setPaintFlags(origTv.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            priceRow.addView(origTv);

            View gap = new View(this);
            priceRow.addView(gap, new LinearLayout.LayoutParams(dp(8), 1));
            String winTag = shortPlatform(card.bestPlatform) + " 预计省" + formatMoney(card.savingsFen);
            priceRow.addView(pill(winTag, MT_RED_SOFT, MT_RED));
        } else if (!isCurrentCheckout && !card.originalPlatform.isEmpty() && !OrderAnalysis.UNKNOWN.equals(card.originalPlatform)) {
            View gap = new View(this);
            priceRow.addView(gap, new LinearLayout.LayoutParams(dp(8), 1));
            priceRow.addView(pill(shortPlatform(card.originalPlatform), MT_DIVIDER, MT_SUB));
        }
        info.addView(priceRow, prLp);

        View divider = new View(this);
        divider.setBackgroundColor(MT_DIVIDER);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, dp(1));
        divLp.topMargin = dp(12);
        divLp.bottomMargin = dp(9);
        box.addView(divider, divLp);

        LinearLayout compareStrip = new LinearLayout(this);
        compareStrip.setOrientation(LinearLayout.HORIZONTAL);
        compareStrip.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(compareStrip, new LinearLayout.LayoutParams(-1, -2));

        boolean mtWin = card.foundBetterDeal && OrderAnalysis.MEITUAN.equals(card.bestPlatform);
        boolean tbWin = card.foundBetterDeal && OrderAnalysis.TAOBAO_ELEME.equals(card.bestPlatform);

        String mtText = formatPlatformStrip("美团", card.meituanOption);
        String tbText = formatPlatformStrip("淘宝闪购", card.taobaoOption);

        TextView mtTv = label(mtText, 12f, mtWin ? MT_RED : MT_SUB, mtWin);
        TextView tbTv = label(tbText, 12f, tbWin ? MT_RED : MT_SUB, tbWin);
        tbTv.setGravity(Gravity.END);
        compareStrip.addView(mtTv, new LinearLayout.LayoutParams(0, -2, 1f));
        compareStrip.addView(tbTv, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView priceHint = label("餐品合计可能不含购卡费，优惠以支付页为准", 11f, MT_SUB, false);
        priceHint.setPadding(0, dp(5), 0, 0);
        box.addView(priceHint, new LinearLayout.LayoutParams(-1, -2));

        String extraNote = collectExtraOffersNote(card);
        if (!extraNote.isEmpty()) {
            TextView offerTv = label("优惠估算（需核实）：" + extraNote, 11.5f, MT_RED, true);
            offerTv.setPadding(dp(9), dp(6), dp(9), dp(6));
            offerTv.setBackground(rounded(MT_RED_SOFT, 8));
            LinearLayout.LayoutParams offLp = new LinearLayout.LayoutParams(-1, -2);
            offLp.topMargin = dp(8);
            box.addView(offerTv, offLp);
        }

        // 「去下单」 button row whenever a winning platform & valid store have been screened
        boolean canGoOrder = card.bestTotalFen != null
                && (OrderAnalysis.MEITUAN.equals(card.bestPlatform) || OrderAnalysis.TAOBAO_ELEME.equals(card.bestPlatform))
                && !"商家待确认".equals(card.merchant);
        if (canGoOrder) {
            LinearLayout actionRow = new LinearLayout(this);
            actionRow.setOrientation(LinearLayout.HORIZONTAL);
            actionRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(-1, -2);
            arLp.topMargin = dp(10);

            String winLabel = card.foundBetterDeal
                    ? "参考价：" + shortPlatform(card.bestPlatform) + " " + formatMoney(card.bestTotalFen)
                    : "参考价：" + shortPlatform(card.bestPlatform) + " " + formatMoney(card.bestTotalFen);
            TextView winTv = label(winLabel, 12f, card.foundBetterDeal ? MT_RED : MT_SUB, card.foundBetterDeal);
            actionRow.addView(winTv, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView goBtn = label("去下单", 13f, card.foundBetterDeal ? Color.WHITE : MT_INK, true);
            goBtn.setGravity(Gravity.CENTER);
            goBtn.setIncludeFontPadding(false);
            goBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
            goBtn.setBackground(rounded(card.foundBetterDeal ? MT_RED : MT_YELLOW, 18));
            goBtn.setElevation(dp(2));
            goBtn.setOnClickListener(v -> onGoToOrderClick(card));
            actionRow.addView(goBtn, new LinearLayout.LayoutParams(-2, -2));

            box.addView(actionRow, arLp);
        }

        return box;
    }

    // Button handlers

    private void onGoToOrderClick(PriceCompareEngine.ComparisonCard card) {
        if (card == null || "商家待确认".equals(card.merchant)) return;
        String targetPlat = OrderAnalysis.MEITUAN.equals(card.bestPlatform)
                ? OrderAnalysis.MEITUAN : OrderAnalysis.TAOBAO_ELEME;
        String cleanDish = stripMultiItemSuffix(card.dishName);
        if (LiveOrderImport.isEnabled(this) && !LiveOrderImport.isRunning()) {
            boolean started = LiveOrderImport.startGoToOrder(this, targetPlat, card.merchant, cleanDish);
            if (started) {
                lastNotice = "正在带你前往" + shortPlatform(targetPlat) + "「" + card.merchant + "」下单页…";
                refreshHeroState();
                mainHandler.removeCallbacks(livePoll);
                if (resumed) mainHandler.postDelayed(livePoll, 700);
                return;
            }
        }
        // Fallback when accessibility service is off: copy store keyword and open winning app directly
        String keyword = LivePriceQuoteParser.searchKeywordForMerchant(card.merchant);
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm != null && !keyword.isEmpty()) {
            cm.setPrimaryClip(ClipData.newPlainText("饭价簿去下单", keyword));
        }
        String pkg = OrderAnalysis.MEITUAN.equals(targetPlat)
                ? "com.sankuai.meituan" : "com.taobao.taobao";
        Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch != null) {
            toast("已打开" + shortPlatform(targetPlat) + "并复制店名，请搜店下单");
            try { startActivity(launch); } catch (RuntimeException ignored) { }
        } else {
            toast("未检测到" + shortPlatform(targetPlat) + "客户端");
        }
    }

    private void onMainButtonClick() {
        if (LiveOrderImport.isRunning()) {
            LiveOrderImport.cancel();
            consumeLiveResult();
            lastNotice = "已停止，已读结果已展示";
            renderScreen();
            return;
        }
        if (!LiveOrderImport.isEnabled(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("开启无障碍服务")
                    .setMessage("开启「饭价簿」无障碍服务后，即可自动识别订单或当前结算页并核对双平台优惠（绝不点击付款）。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("去开启", (d, w) -> {
                        awaitingAccessibilitySettings = true;
                        try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
                        catch (RuntimeException err) {
                            awaitingAccessibilitySettings = false;
                            toast("无法打开系统设置，请手动开启无障碍权限");
                        }
                    }).show();
            return;
        }

        boolean started;
        if (activeMode == MODE_CURRENT_CHECKOUT) {
            started = LiveOrderImport.startCurrentCheckoutCompare(this);
            lastNotice = "正在切回当前结算页识别店名与菜品…";
        } else {
            String fallbackMerchant = "";
            String fallbackDish = "";
            List<PriceCompareEngine.ComparisonCard> existing = computeDisplayHistoryCards();
            for (PriceCompareEngine.ComparisonCard c : existing) {
                if (!"商家待确认".equals(c.merchant)) {
                    fallbackMerchant = c.merchant;
                    if (!"待确认菜品".equals(c.dishName)) fallbackDish = stripMultiItemSuffix(c.dishName);
                    break;
                }
            }
            started = LiveOrderImport.startOneTapSaveFlow(this, fallbackMerchant, fallbackDish);
            lastNotice = "已开始一键双平台比价…";
        }

        if (!started) {
            toast("请确认已安装美团或淘宝，且无障碍服务已开启");
            return;
        }
        refreshHeroState();
        mainHandler.removeCallbacks(livePoll);
        if (resumed) mainHandler.postDelayed(livePoll, 700);
    }

    private boolean consumeLiveResult() {
        LiveOrderImport.Result result = LiveOrderImport.takeResult();
        if (result == null) return false;

        if ("checkout_compare".equals(result.resultKind)) {
            activeMode = MODE_CURRENT_CHECKOUT;
            // A failed scan must not show the previous store as the current checkout.
            appState.lastCheckout = result.checkoutBaseline;
            if (result.checkoutBaseline != null) {
                LocalOrderStore.recordCompareHistory(appState, result.checkoutBaseline);
            }
        }

        if (result.records != null && !result.records.isEmpty()) {
            int remaining = Math.max(0, MAX_CAPTURES - appState.drafts.size());
            for (int i = 0; i < result.records.size() && i < remaining; i++) {
                String rec = result.records.get(i);
                if (rec == null || rec.trim().isEmpty() || rec.length() > MAX_LIVE_RECORD_CHARS) continue;
                String trimmed = rec.trim();
                String src = (result.recordSources != null && i < result.recordSources.size())
                        ? result.recordSources.get(i) : result.source;
                String thumb = result.dishImages.getOrDefault("record:" + i, "");

                // Deduplicate identical drafts (updating thumbnail if the new capture has one!)
                LocalOrderStore.DraftRecord duplicate = findDuplicateDraft(trimmed);
                if (duplicate != null) {
                    if (duplicate.dishImagePath.isEmpty() && !thumb.isEmpty()) {
                        duplicate.dishImagePath = thumb;
                        appState.dishImages.put("capture:" + duplicate.id, thumb);
                    }
                    continue;
                }
                String draftId = "订单 " + appState.nextCapture++;
                appState.drafts.add(new LocalOrderStore.DraftRecord(draftId, src, trimmed, thumb));
                if (!thumb.isEmpty()) appState.dishImages.put("capture:" + draftId, thumb);

                // Also index valid imported orders into searchable compareHistory
                recordDraftIntoCompareHistory(draftId, src, trimmed, thumb);
            }
        }
        for (Map.Entry<String, String> entry : result.dishImages.entrySet()) {
            if (entry.getKey().startsWith("dish:") && !entry.getValue().isEmpty()) {
                appState.dishImages.put(entry.getKey(), entry.getValue());
            }
        }

        List<PromoCodeCatalog.PromoEntry> incomingPromos = new ArrayList<>();
        if (result.updatedPromo != null) incomingPromos.add(result.updatedPromo);
        if (result.updatedPromos != null) incomingPromos.addAll(result.updatedPromos);
        for (PromoCodeCatalog.PromoEntry updated : incomingPromos) {
            if (updated == null || updated.claimedVoucher == null) continue;
            for (int i = 0; i < appState.promos.size(); i++) {
                PromoCodeCatalog.PromoEntry old = appState.promos.get(i);
                if (old.platform.equals(updated.platform) && old.code.equals(updated.code)) {
                    appState.promos.set(i, updated);
                    break;
                }
            }
        }

        List<LivePriceQuoteParser.PlatformQuote> incomingQuotes = new ArrayList<>();
        if (result.liveQuote != null) incomingQuotes.add(result.liveQuote);
        if (result.liveQuotes != null) incomingQuotes.addAll(result.liveQuotes);
        for (LivePriceQuoteParser.PlatformQuote quote : incomingQuotes) {
            if (quote == null || quote.kind != LivePriceQuoteParser.QuoteKind.CHECKOUT_FINAL) continue;
            // Preserve the best existing image and avoid replacing a better same-run checkout quote with a worse one
            LivePriceQuoteParser.PlatformQuote matchingOld = null;
            for (LivePriceQuoteParser.PlatformQuote old : appState.quotes) {
                if (old.platform.equals(quote.platform)
                        && LivePriceQuoteParser.merchantSimilarity(old.merchant, quote.merchant) >= 0.60
                        && LivePriceQuoteParser.dishSimilarity(old.dishName, quote.dishName) >= 0.45) {
                    matchingOld = old;
                    break;
                }
            }
            if (matchingOld != null && Math.abs(quote.capturedAtMillis - matchingOld.capturedAtMillis) < 180_000L) {
                long oldEff = matchingOld.optimizedTotalFen != null ? matchingOld.optimizedTotalFen : matchingOld.finalTotalFen;
                long newEff = quote.optimizedTotalFen != null ? quote.optimizedTotalFen : quote.finalTotalFen;
                if (newEff > oldEff) continue;
            }
            appState.quotes.removeIf(old -> old.platform.equals(quote.platform)
                    && LivePriceQuoteParser.merchantSimilarity(old.merchant, quote.merchant) >= 0.60
                    && LivePriceQuoteParser.dishSimilarity(old.dishName, quote.dishName) >= 0.45);
            appState.quotes.add(quote);
            if (!quote.dishImagePath.isEmpty() && !quote.dishName.isEmpty()) {
                appState.dishImages.put("dish:" + quote.dishName, quote.dishImagePath);
            }
            if (!quote.merchant.isEmpty() && !quote.dishName.isEmpty() && quote.finalTotalFen != null) {
                LocalOrderStore.recordCompareHistoryIfAbsent(appState, new LiveOrderImport.CheckoutBaseline(
                        quote.platform, quote.merchant, quote.dishName, quote.dishImagePath,
                        quote.finalTotalFen, quote.capturedAtMillis));
            }
        }

        LocalOrderStore.save(this, appState);
        if ("checkout_compare".equals(result.resultKind) && appState.lastCheckout != null) {
            PriceCompareEngine.ComparisonCard card = computeCurrentCheckoutCard();
            lastNotice = (card != null && card.foundBetterDeal)
                    ? "当前订单 · 预计省 " + formatMoney(card.savingsFen)
                    : "已识别当前订单：" + appState.lastCheckout.merchant + " · " + appState.lastCheckout.dishName;
        } else {
            lastNotice = result.status == null ? "已完成比价" : result.status;
        }
        renderScreen();
        return true;
    }

    private LocalOrderStore.DraftRecord findDuplicateDraft(String text) {
        for (LocalOrderStore.DraftRecord d : appState.drafts) {
            if (d.text.trim().equals(text)) return d;
        }
        return null;
    }

    private void recordDraftIntoCompareHistory(String draftId, String src, String text, String thumb) {
        OrderAnalysis.Report rep = OrderAnalysis.analyze(Collections.singletonList(
                new OrderAnalysis.Capture(draftId, text, src)));
        if (rep.orders.isEmpty()) return;
        OrderAnalysis.Order order = rep.orders.get(0);
        Long total = PriceCompareEngine.resolveOriginalTotal(order);
        if (!order.merchant.isEmpty() && total != null) {
            String dish = stripMultiItemSuffix(PriceCompareEngine.primaryDishName(order));
            LocalOrderStore.recordCompareHistory(appState, new LiveOrderImport.CheckoutBaseline(
                    order.source, order.merchant, dish, thumb, total, System.currentTimeMillis()));
        }
    }

    private PriceCompareEngine.ComparisonCard computeCurrentCheckoutCard() {
        return buildCardFromBaseline(appState.lastCheckout, "current-checkout", "CURRENTCHECKOUT01");
    }

    private PriceCompareEngine.ComparisonCard buildCardFromBaseline(LiveOrderImport.CheckoutBaseline base,
                                                                    String captureId, String syntheticOrderId) {
        if (base == null || base.currentTotalFen == null || base.merchant.isEmpty()) return null;
        LocalDate date = base.capturedAtMillis > 0
                ? Instant.ofEpochMilli(base.capturedAtMillis).atZone(ZoneId.systemDefault()).toLocalDate()
                : LocalDate.now();
        String dish = base.dishName.isEmpty() ? "当前结算商品" : base.dishName;
        String synthetic = "来源：" + base.platform
                + "\n商家：" + base.merchant
                + "\n订单号：" + syntheticOrderId
                + "\n日期：" + date
                + "\n状态：已送达"
                + "\n菜名：" + dish + " 数量：1"
                + "\n订单实付：" + String.format(Locale.ROOT, "%.2f", base.currentTotalFen / 100.0);
        OrderAnalysis.Report rep = OrderAnalysis.analyze(Collections.singletonList(
                new OrderAnalysis.Capture(captureId, synthetic, base.platform)));
        if (rep.orders.isEmpty()) return null;
        Map<String, String> imageMap = new LinkedHashMap<>(appState.dishImages);
        if (!base.dishImagePath.isEmpty()) {
            imageMap.put("capture:" + captureId, base.dishImagePath);
            imageMap.put("dish:" + dish, base.dishImagePath);
        }
        List<PriceCompareEngine.ComparisonCard> list = PriceCompareEngine.compareReport(
                rep, appState.quotes, appState.promos, imageMap);
        return list.isEmpty() ? null : list.get(0);
    }

    private List<PriceCompareEngine.ComparisonCard> computeDraftCards() {
        List<OrderAnalysis.Capture> captures = new ArrayList<>();
        Map<String, String> imageMap = new LinkedHashMap<>(appState.dishImages);
        for (LocalOrderStore.DraftRecord d : appState.drafts) {
            captures.add(new OrderAnalysis.Capture(d.id, d.text, d.source));
            if (!d.dishImagePath.isEmpty()) imageMap.put("capture:" + d.id, d.dishImagePath);
        }
        OrderAnalysis.Report report = OrderAnalysis.analyze(captures);
        return PriceCompareEngine.compareReport(report, appState.quotes, appState.promos, imageMap);
    }

    /**
     * Cards shown on the 「历史订单」 tab:
     * Prioritizes real imported orders with valid merchant/dish/photo and real cross-platform checkout quotes,
     * hiding empty legacy stubs ("商家待确认" + "待确认菜品") whenever real cards exist.
     */
    private List<PriceCompareEngine.ComparisonCard> computeDisplayHistoryCards() {
        List<PriceCompareEngine.ComparisonCard> rawDrafts = computeDraftCards();
        List<PriceCompareEngine.ComparisonCard> merged = new ArrayList<>();
        for (PriceCompareEngine.ComparisonCard card : rawDrafts) {
            if ("商家待确认".equals(card.merchant) && "待确认菜品".equals(card.dishName)) continue;
            PriceCompareEngine.mergeDedupCard(merged, card);
        }
        // Also merge verified historical comparison records that already have real merchant + dish + photo
        for (int i = 0; i < appState.compareHistory.size(); i++) {
            LiveOrderImport.CheckoutBaseline h = appState.compareHistory.get(i);
            PriceCompareEngine.ComparisonCard c = buildCardFromBaseline(h, "cmp-hist-" + i, "CMPHIST" + String.format(Locale.ROOT, "%04d", i));
            if (c == null) continue;
            PriceCompareEngine.mergeDedupCard(merged, c);
        }
        if (merged.isEmpty()) return rawDrafts;
        merged.sort((a, b) -> {
            int r = Integer.compare(PriceCompareEngine.cardRichness(b), PriceCompareEngine.cardRichness(a));
            if (r != 0) return r;
            return Long.compare(b.savingsFen, a.savingsFen);
        });
        return merged;
    }

    private List<PriceCompareEngine.ComparisonCard> computeAllSearchableCards() {
        List<PriceCompareEngine.ComparisonCard> all = new ArrayList<>(computeDisplayHistoryCards());
        PriceCompareEngine.ComparisonCard cur = computeCurrentCheckoutCard();
        if (cur != null) PriceCompareEngine.mergeDedupCard(all, cur);
        return all;
    }

    private static String stripMultiItemSuffix(String dishName) {
        if (dishName == null) return "";
        return dishName.replaceAll("\\s*等\\d+件$", "").trim();
    }

    private String formatPlatformStrip(String name, PriceCompareEngine.PlatformOption opt) {
        if (opt == null || opt.totalFen == null) return name + " 未实测";
        if (opt.status == PriceCompareEngine.OptionStatus.LIVE_CHECKOUT_VERIFIED) {
            if (opt.rawCheckoutFen != null && opt.totalFen < opt.rawCheckoutFen) {
                return name + "预估 " + formatMoney(opt.totalFen) + "(原" + formatMoney(opt.rawCheckoutFen) + ")";
            }
            return name + "合计 " + formatMoney(opt.totalFen);
        }
        return name + "历史 " + formatMoney(opt.totalFen);
    }

    private String collectExtraOffersNote(PriceCompareEngine.ComparisonCard card) {
        List<String> parts = new ArrayList<>();
        if (!card.taobaoOption.extraOffersSummary.isEmpty()) {
            parts.add("淘宝[" + card.taobaoOption.extraOffersSummary + "]");
        }
        if (!card.meituanOption.extraOffersSummary.isEmpty()) {
            parts.add("美团[" + card.meituanOption.extraOffersSummary + "]");
        }
        return String.join("；", parts);
    }

    private String shortPlatform(String platform) {
        return OrderAnalysis.MEITUAN.equals(platform) ? "美团" : "淘宝闪购";
    }

    private String formatMoney(Long fen) {
        return fen == null ? "--" : "¥" + formatNumber(fen);
    }

    private String formatNumber(long fen) {
        String s = String.format(Locale.ROOT, "%.2f", fen / 100.0);
        if (s.endsWith(".00")) return s.substring(0, s.length() - 3);
        if (s.endsWith("0")) return s.substring(0, s.length() - 1);
        return s;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
