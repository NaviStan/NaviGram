package org.telegram.ui.NaviEngine;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;

import androidx.exifinterface.media.ExifInterface;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;

public final class NaviMetadataStripper {

    private static final int MAX_DIMENSION = 4096;

    private NaviMetadataStripper() {
    }

    public static String stripMetadata(Context context, String filePath, Uri contentUri) {
        if (context == null) {
            return filePath;
        }
        if ((filePath == null || filePath.trim().isEmpty()) && contentUri == null) {
            return filePath;
        }

        if (filePath != null && !filePath.trim().isEmpty()) {
            String lower = filePath.toLowerCase(Locale.US);
            if (!lower.endsWith(".jpg") && !lower.endsWith(".jpeg") && !lower.endsWith(".png")) {
                return filePath;
            }
            File src = new File(filePath);
            if (!src.exists() || !src.isFile()) {
                return filePath;
            }
        }

        Bitmap decoded = null;
        Bitmap finalBitmap = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream is = openInput(context, filePath, contentUri)) {
                if (is == null) return filePath;
                BitmapFactory.decodeStream(is, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return filePath;
            }

            boolean isPng = (bounds.outMimeType != null && bounds.outMimeType.toLowerCase(Locale.US).contains("png"))
                    || (filePath != null && filePath.toLowerCase(Locale.US).endsWith(".png"));

            int rotationDegrees = 0;
            try (InputStream exifStream = openInput(context, filePath, contentUri)) {
                if (exifStream != null) {
                    ExifInterface exif = new ExifInterface(exifStream);
                    int orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                    if (orientation == ExifInterface.ORIENTATION_ROTATE_90) rotationDegrees = 90;
                    else if (orientation == ExifInterface.ORIENTATION_ROTATE_180) rotationDegrees = 180;
                    else if (orientation == ExifInterface.ORIENTATION_ROTATE_270) rotationDegrees = 270;
                }
            } catch (Exception ignored) {
            }

            int sampleSize = 1;
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            while ((w / sampleSize) > MAX_DIMENSION || (h / sampleSize) > MAX_DIMENSION) {
                sampleSize *= 2;
            }

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = sampleSize;
            decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            try (InputStream is = openInput(context, filePath, contentUri)) {
                if (is == null) return filePath;
                decoded = BitmapFactory.decodeStream(is, null, decodeOpts);
            }
            if (decoded == null) {
                return filePath;
            }

            if (rotationDegrees != 0) {
                Matrix matrix = new Matrix();
                matrix.postRotate(rotationDegrees);
                finalBitmap = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), matrix, true);
            } else {
                finalBitmap = decoded;
            }

            File cleanDir = new File(context.getCacheDir(), "navi_clean");
            if (!cleanDir.exists() && !cleanDir.mkdirs()) {
                return filePath;
            }
            cleanOldFiles(cleanDir);

            String ext = isPng ? ".png" : ".jpg";
            File outFile = new File(cleanDir, "clean_" + System.currentTimeMillis() + "_" + Math.abs(bounds.outWidth ^ bounds.outHeight) + ext);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                Bitmap.CompressFormat fmt = isPng ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG;
                int quality = isPng ? 100 : 95;
                if (!finalBitmap.compress(fmt, quality, fos)) {
                    return filePath;
                }
                fos.flush();
            }
            return outFile.getAbsolutePath();
        } catch (Throwable t) {
            return filePath;
        } finally {
            if (finalBitmap != null && finalBitmap != decoded && !finalBitmap.isRecycled()) {
                try {
                    finalBitmap.recycle();
                } catch (Exception ignored) {
                }
            }
            if (decoded != null && !decoded.isRecycled()) {
                try {
                    decoded.recycle();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static InputStream openInput(Context context, String filePath, Uri uri) throws Exception {
        if (filePath != null && !filePath.trim().isEmpty()) {
            File f = new File(filePath);
            if (f.exists()) {
                return new FileInputStream(f);
            }
        }
        if (uri != null) {
            return context.getContentResolver().openInputStream(uri);
        }
        return null;
    }

    private static void cleanOldFiles(File dir) {
        try {
            File[] files = dir.listFiles();
            if (files == null || files.length <= 25) return;
            long cutoff = System.currentTimeMillis() - 60L * 60L * 1000L;
            for (File f : files) {
                if (f.lastModified() < cutoff) {
                    f.delete();
                }
            }
        } catch (Exception ignored) {
        }
    }
}
