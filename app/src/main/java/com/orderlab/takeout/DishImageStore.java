package com.orderlab.takeout;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Manages local cropped dish thumbnails (from live window OCR, imported screenshots, or bundled demo assets).
 * All files remain strictly in app-private storage.
 */
final class DishImageStore {
    static final String ASSET_PREFIX = "asset://";
    private static final String DIR_NAME = "dish_images";
    private static final int THUMB_PX = 240;

    private DishImageStore() { }

    static String saveCrop(Context context, Bitmap source, ReceiptRows.DishRegion region) {
        if (context == null || source == null || source.isRecycled() || region == null) return "";
        int left = Math.max(0, Math.min(region.left, source.getWidth() - 1));
        int top = Math.max(0, Math.min(region.top, source.getHeight() - 1));
        int right = Math.max(left + 1, Math.min(region.right, source.getWidth()));
        int bottom = Math.max(top + 1, Math.min(region.bottom, source.getHeight()));
        int width = right - left;
        int height = bottom - top;
        if (width < 32 || height < 32) return "";

        Bitmap crop = null;
        Bitmap scaled = null;
        try {
            crop = Bitmap.createBitmap(source, left, top, width, height);
            if (isNearlyBlank(crop)) return "";
            scaled = Bitmap.createScaledBitmap(crop, THUMB_PX, THUMB_PX, true);
            File dir = new File(context.getFilesDir(), DIR_NAME);
            if (!dir.exists() && !dir.mkdirs()) return "";
            File outFile = new File(dir, hashKey(region.name) + ".jpg");
            try (FileOutputStream out = new FileOutputStream(outFile)) {
                scaled.compress(Bitmap.CompressFormat.JPEG, 86, out);
            }
            return outFile.getAbsolutePath();
        } catch (Exception ignored) {
            return "";
        } finally {
            if (scaled != null && scaled != crop) scaled.recycle();
            if (crop != null) crop.recycle();
        }
    }

    static String saveFromUri(Context context, Uri uri, String dishKey) {
        if (context == null || uri == null) return "";
        Bitmap raw = null;
        Bitmap scaled = null;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) return "";
            raw = BitmapFactory.decodeStream(in);
            if (raw == null) return "";
            int side = Math.min(raw.getWidth(), raw.getHeight());
            int x = Math.max(0, (raw.getWidth() - side) / 2);
            int y = Math.max(0, (raw.getHeight() - side) / 2);
            Bitmap square = Bitmap.createBitmap(raw, x, y, side, side);
            scaled = Bitmap.createScaledBitmap(square, THUMB_PX, THUMB_PX, true);
            if (square != raw) square.recycle();
            File dir = new File(context.getFilesDir(), DIR_NAME);
            if (!dir.exists() && !dir.mkdirs()) return "";
            File outFile = new File(dir, hashKey(dishKey + "|" + System.currentTimeMillis()) + ".jpg");
            try (FileOutputStream out = new FileOutputStream(outFile)) {
                scaled.compress(Bitmap.CompressFormat.JPEG, 88, out);
            }
            return outFile.getAbsolutePath();
        } catch (Exception ignored) {
            return "";
        } finally {
            if (scaled != null) scaled.recycle();
            if (raw != null) raw.recycle();
        }
    }

    static Bitmap loadBitmap(Context context, String path) {
        if (context == null || path == null || path.trim().isEmpty()) return null;
        try {
            if (path.startsWith(ASSET_PREFIX)) {
                String asset = path.substring(ASSET_PREFIX.length());
                try (InputStream in = context.getAssets().open(asset)) {
                    return BitmapFactory.decodeStream(in);
                }
            }
            File file = new File(path);
            if (!file.isFile()) return null;
            return BitmapFactory.decodeFile(file.getAbsolutePath());
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Generates a clean Meituan-style warm food tile when an order has no captured thumbnail yet. */
    static Bitmap createPlaceholderBitmap(String dishName, String merchant) {
        Bitmap bmp = Bitmap.createBitmap(THUMB_PX, THUMB_PX, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        int hash = Math.abs((dishName + "|" + merchant).hashCode());
        int[][] palettes = {
                {0xFFFFE57F, 0xFFFFCA28},
                {0xFFFFCC80, 0xFFFF9800},
                {0xFFFFD180, 0xFFFFAB40},
                {0xFFFFE082, 0xFFFFB300}
        };
        int[] colors = palettes[hash % palettes.length];
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setShader(new LinearGradient(0, 0, THUMB_PX, THUMB_PX, colors[0], colors[1], Shader.TileMode.CLAMP));
        canvas.drawRoundRect(new RectF(0, 0, THUMB_PX, THUMB_PX), 24f, 24f, bg);

        Paint plate = new Paint(Paint.ANTI_ALIAS_FLAG);
        plate.setColor(0x55FFFFFF);
        canvas.drawCircle(THUMB_PX * 0.5f, THUMB_PX * 0.5f, THUMB_PX * 0.30f, plate);

        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(0xFF222222);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        text.setTextSize(68f);
        String badge = firstMeaningfulChar(dishName);
        canvas.drawText(badge, THUMB_PX * 0.5f, THUMB_PX * 0.59f, text);
        return bmp;
    }

    private static String firstMeaningfulChar(String name) {
        if (name == null) return "餐";
        String cleaned = name.replaceAll("【[^】]*】|\\[[^\\]]*\\]|[\\s+＋()（）]", "");
        return cleaned.isEmpty() ? "餐" : cleaned.substring(0, 1);
    }

    /** Rejects nearly solid flat background crops so we only keep real dish photos. */
    private static boolean isNearlyBlank(Bitmap bmp) {
        int stepX = Math.max(1, bmp.getWidth() / 12);
        int stepY = Math.max(1, bmp.getHeight() / 12);
        long sum = 0, sumSq = 0;
        int count = 0;
        for (int y = 0; y < bmp.getHeight(); y += stepY) {
            for (int x = 0; x < bmp.getWidth(); x += stepX) {
                int pixel = bmp.getPixel(x, y);
                int lum = (Color.red(pixel) * 30 + Color.green(pixel) * 59 + Color.blue(pixel) * 11) / 100;
                sum += lum;
                sumSq += (long) lum * lum;
                count++;
            }
        }
        if (count == 0) return true;
        double mean = (double) sum / count;
        double variance = (double) sumSq / count - mean * mean;
        return variance < 95.0;
    }

    private static String hashKey(String raw) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest((raw == null ? "" : raw).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 12; i++) hex.append(String.format("%02x", bytes[i]));
            return hex.toString();
        } catch (Exception e) {
            return String.valueOf(Math.abs((raw == null ? "" : raw).hashCode()));
        }
    }
}
