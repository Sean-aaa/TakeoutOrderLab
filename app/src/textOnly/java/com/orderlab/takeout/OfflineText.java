package com.orderlab.takeout;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import java.util.List;

final class OfflineText {
    static boolean available() { return false; }

    static List<ReceiptRows.Label> readPositioned(Bitmap bitmap) throws Exception {
        throw new UnsupportedOperationException("当前构建未包含本地截图 OCR");
    }

    static final class ImageReadResult {
        final String text;
        final String firstDishImagePath;
        final java.util.Map<String, String> dishImages;

        ImageReadResult(String text, java.util.Map<String, String> dishImages) {
            this.text = text == null ? "" : text;
            this.dishImages = java.util.Collections.emptyMap();
            this.firstDishImagePath = "";
        }
    }

    static String read(Context context, Uri uri) {
        throw new UnsupportedOperationException("当前构建仅支持文字导入");
    }

    static ImageReadResult readWithThumbnails(Context context, Uri uri) {
        throw new UnsupportedOperationException("当前构建仅支持文字导入");
    }

    static String readSample(Context context, String asset) {
        throw new UnsupportedOperationException("当前构建仅支持文字导入");
    }
}
