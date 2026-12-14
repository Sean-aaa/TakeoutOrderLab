package com.orderlab.takeout;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Recognizes one Android window in memory and optionally crops visible dish thumbnails. */
final class OrderWindowOcr {
    static final int RECOGNITION_FAILED = -1;

    private OrderWindowOcr() { }

    static void capture(AccessibilityService service, int windowId, Executor worker,
                        Consumer<Frame> success, IntConsumer failure) {
        Executor main = service.getMainExecutor();
        service.takeScreenshotOfWindow(windowId, worker, new AccessibilityService.TakeScreenshotCallback() {
            @Override public void onSuccess(AccessibilityService.ScreenshotResult screenshot) {
                Frame frame;
                try {
                    frame = recognize(service.getApplicationContext(), screenshot);
                } catch (Exception error) {
                    main.execute(() -> failure.accept(RECOGNITION_FAILED));
                    return;
                }
                main.execute(() -> success.accept(frame));
            }

            @Override public void onFailure(int errorCode) {
                main.execute(() -> failure.accept(errorCode));
            }
        });
    }

    private static Frame recognize(Context context, AccessibilityService.ScreenshotResult screenshot) throws Exception {
        Bitmap image;
        try (HardwareBuffer buffer = screenshot.getHardwareBuffer()) {
            Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.getColorSpace());
            if (hardware == null) throw new IllegalStateException("Missing screenshot image");
            try { image = hardware.copy(Bitmap.Config.ARGB_8888, false); }
            finally { hardware.recycle(); }
        }
        if (image == null) throw new IllegalStateException("Missing readable screenshot image");
        try {
            List<ReceiptRows.Label> rows = OfflineText.readPositioned(image);
            Map<String, String> dishImages = new LinkedHashMap<>();
            List<ReceiptRows.DishRegion> regions = ReceiptRows.locateDishThumbnails(rows, image.getWidth(), image.getHeight());
            int cropped = 0;
            for (ReceiptRows.DishRegion region : regions) {
                if (cropped >= 4) break;
                String saved = DishImageStore.saveCrop(context, image, region);
                if (!saved.isEmpty()) {
                    dishImages.put(region.name, saved);
                    cropped++;
                }
            }
            return new Frame(image.getWidth(), image.getHeight(), rows, dishImages);
        } finally {
            image.recycle();
        }
    }

    static final class Frame {
        final int width, height;
        final List<ReceiptRows.Label> rows;
        final Map<String, String> dishImages;

        Frame(int width, int height, List<ReceiptRows.Label> rows, Map<String, String> dishImages) {
            this.width = width;
            this.height = height;
            this.rows = rows;
            this.dishImages = dishImages == null ? Collections.emptyMap() : Collections.unmodifiableMap(dishImages);
        }
    }
}
