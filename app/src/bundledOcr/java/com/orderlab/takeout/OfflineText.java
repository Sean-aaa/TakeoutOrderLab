package com.orderlab.takeout;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import java.util.concurrent.TimeUnit;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class OfflineText {
    static boolean available() { return true; }

    /** Background-thread API. The caller retains ownership of the bitmap; nothing is persisted. */
    static List<ReceiptRows.Label> readPositioned(Bitmap bitmap) throws Exception {
        if (bitmap == null || bitmap.isRecycled()) throw new IllegalArgumentException("Unreadable image");
        List<ReceiptRows.Label> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try (TextRecognizer recognizer = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build())) {
            Text text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 25, TimeUnit.SECONDS);
            for (Text.TextBlock block : text.getTextBlocks()) for (Text.Line line : block.getLines()) {
                List<ReceiptRows.Label> segments = splitPositionedLine(line, bitmap.getWidth(), bitmap.getHeight());
                // Never emit both a compound title line and all its constituent elements.
                for (ReceiptRows.Label label : segments) {
                    String key = label.text + "|" + label.left + "|" + label.top + "|" + label.right + "|" + label.bottom;
                    if (seen.add(key)) result.add(label);
                }
            }
        }
        result.sort(Comparator.comparingInt((ReceiptRows.Label l) -> l.top).thenComparingInt(l -> l.left));
        return Collections.unmodifiableList(result);
    }

    private static List<ReceiptRows.Label> splitPositionedLine(Text.Line line, int width, int height) {
        Rect bounds = line.getBoundingBox();
        if (!valid(bounds, width, height)) return Collections.emptyList();
        String full = normalized(line.getText());
        if (full.isEmpty()) return Collections.emptyList();
        // An already isolated amount/quantity has trustworthy line geometry; keep the complete token.
        if (full.matches("(?:实付|单品实付)?\\s*[¥￥]?\\s*[0-9]{1,7}(?:\\.[0-9]{1,2})?元?")
                || full.matches("(?:[×xX*]|数量\\s*[:：]?)\\s*[0-9]{1,3}"))
            return Collections.singletonList(positioned(full, bounds));
        List<Text.Element> elements = new ArrayList<>();
        for (Text.Element element : line.getElements()) if (valid(element.getBoundingBox(), width, height)
                && !normalized(element.getText()).isEmpty()) elements.add(element);
        elements.sort(Comparator.comparingInt(e -> e.getBoundingBox().left));
        if (elements.size() < 2) return Collections.singletonList(positioned(full, bounds));
        List<ReceiptRows.Label> groups = new ArrayList<>();
        StringBuilder group = new StringBuilder();
        Rect groupBounds = null;
        int role = 0; // 0: title/label, 1: money, 2: quantity
        for (Text.Element element : elements) {
            String value = normalized(element.getText());
            Rect box = element.getBoundingBox();
            boolean moneyStart = value.matches("^(?:实付|单品实付|[¥￥]).*");
            boolean quantityStart = value.matches("^(?:[×xX*](?:\\s*[0-9]+)?|数量\\s*[:：]?.*)$");
            int nextRole = moneyStart ? 1 : quantityStart ? 2 : role;
            boolean horizontalGap = groupBounds != null && box.left - groupBounds.right > Math.max(18, width * .065);
            boolean semanticBreak = groupBounds != null && (moneyStart && role != 1 || quantityStart && role != 2);
            if (groupBounds != null && (horizontalGap || semanticBreak)) {
                groups.add(positioned(group.toString().trim(), groupBounds));
                group.setLength(0); groupBounds = null;
                role = moneyStart ? 1 : quantityStart ? 2 : 0;
            } else role = nextRole;
            if (group.length() > 0) group.append(' ');
            group.append(value);
            if (groupBounds == null) groupBounds = new Rect(box);
            else groupBounds.union(box);
        }
        if (groupBounds != null) groups.add(positioned(group.toString().trim(), groupBounds));
        // If no column/semantic boundary was demonstrated, preserve the recognizer's Chinese compound line.
        if (groups.size() < 2) return Collections.singletonList(positioned(full, bounds));
        return groups;
    }

    private static boolean valid(Rect rect, int width, int height) {
        return rect != null && rect.left >= 0 && rect.top >= 0 && rect.right > rect.left && rect.bottom > rect.top
                && rect.right <= width && rect.bottom <= height;
    }
    private static ReceiptRows.Label positioned(String text, Rect rect) {
        return new ReceiptRows.Label(text, rect.left, rect.top, rect.right, rect.bottom);
    }
    private static String normalized(String value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("\\s+", " ").trim();
    }

    static final class ImageReadResult {
        final String text;
        final String firstDishImagePath;
        final java.util.Map<String, String> dishImages;

        ImageReadResult(String text, java.util.Map<String, String> dishImages) {
            this.text = text == null ? "" : text;
            this.dishImages = dishImages == null ? Collections.emptyMap() : Collections.unmodifiableMap(dishImages);
            this.firstDishImagePath = this.dishImages.isEmpty() ? "" : this.dishImages.values().iterator().next();
        }
    }

    static String read(Context context, Uri uri) throws Exception {
        return recognize(load(context, uri));
    }

    static ImageReadResult readWithThumbnails(Context context, Uri uri) throws Exception {
        Bitmap bitmap = load(context, uri);
        if (bitmap == null) throw new IllegalArgumentException("Unreadable image");
        java.util.Map<String, String> thumbs = new java.util.LinkedHashMap<>();
        try {
            if (bitmap.getHeight() <= 3600) {
                List<ReceiptRows.Label> positioned = readPositioned(bitmap);
                List<ReceiptRows.DishRegion> regions = ReceiptRows.locateDishThumbnails(positioned, bitmap.getWidth(), bitmap.getHeight());
                int cropped = 0;
                for (ReceiptRows.DishRegion region : regions) {
                    if (cropped >= 3) break;
                    String saved = DishImageStore.saveCrop(context, bitmap, region);
                    if (!saved.isEmpty()) {
                        thumbs.put(region.name, saved);
                        cropped++;
                    }
                }
            }
            String fullText = recognize(bitmap);
            return new ImageReadResult(fullText, thumbs);
        } catch (Exception error) {
            if (!bitmap.isRecycled()) bitmap.recycle();
            throw error;
        }
    }

    static String readSample(Context context, String asset) throws Exception {
        try (InputStream stream = context.getAssets().open(asset)) {
            return recognize(BitmapFactory.decodeStream(stream));
        }
    }

    private static String recognize(Bitmap bitmap) throws Exception {
        if (bitmap == null) throw new IllegalArgumentException("Unreadable image");
        StringBuilder result = new StringBuilder();
        try (TextRecognizer recognizer = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build())) {
            for (int top = 0; top < bitmap.getHeight();) {
                int height = Math.min(3200, bitmap.getHeight() - top);
                Bitmap part = Bitmap.createBitmap(bitmap, 0, top, bitmap.getWidth(), height);
                try {
                    String recognized = Tasks.await(recognizer.process(InputImage.fromBitmap(part, 0)), 25, TimeUnit.SECONDS).getText();
                    if (result.length() > 0) result.append('\n');
                    result.append(recognized);
                } finally {
                    if (part != bitmap) part.recycle();
                }
                top += height;
            }
        } finally {
            bitmap.recycle();
        }
        return result.toString();
    }

    @SuppressWarnings("deprecation")
    private static Bitmap load(Context context, Uri uri) throws Exception {
        if (Build.VERSION.SDK_INT < 28) return MediaStore.Images.Media.getBitmap(context.getContentResolver(), uri);
        ImageDecoder.Source source = ImageDecoder.createSource(context.getContentResolver(), uri);
        return ImageDecoder.decodeBitmap(source, (decoder, info, imageSource) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int width = info.getSize().getWidth(), height = info.getSize().getHeight();
            double scale = Math.min(1.0, Math.min(1600.0 / width, 18000.0 / height));
            if (scale < 1.0) decoder.setTargetSize(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)));
        });
    }
}
