package com.rtk.crawler;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import java.util.Locale;

final class Util {
    private Util() {}

    static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    static void pace(long min, long max) {
        if (max <= 0) return;
        long span = Math.max(0, max - min);
        sleep(min + (span == 0 ? 0 : (long) (Math.random() * span)));
    }

    /** "dhash16:rrggbb" — dHash 8x8 plus average RGB. */
    static String imageSignature(File file) throws Exception {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        Bitmap src = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        if (src == null) throw new Exception("图片解码失败");
        try {
            Bitmap small = Bitmap.createScaledBitmap(src, 9, 8, true);
            int[] px = new int[72];
            small.getPixels(px, 0, 9, 0, 0, 9, 8);
            if (small != src) small.recycle();
            long bits = 0;
            for (int row = 0; row < 8; row++) {
                for (int col = 0; col < 8; col++) {
                    int a = px[row * 9 + col];
                    int b = px[row * 9 + col + 1];
                    int la = (299 * ((a >> 16) & 0xff) + 587 * ((a >> 8) & 0xff) + 114 * (a & 0xff)) / 1000;
                    int lb = (299 * ((b >> 16) & 0xff) + 587 * ((b >> 8) & 0xff) + 114 * (b & 0xff)) / 1000;
                    bits = (bits << 1) | (la > lb ? 1 : 0);
                }
            }
            Bitmap one = Bitmap.createScaledBitmap(src, 1, 1, true);
            int c = one.getPixel(0, 0);
            if (one != src) one.recycle();
            String color = String.format(Locale.US, "%02x%02x%02x",
                    (c >> 16) & 0xff, (c >> 8) & 0xff, c & 0xff);
            return String.format(Locale.US, "%016x:%s", bits, color);
        } finally {
            src.recycle();
        }
    }

    static boolean nearDuplicate(String signature, List<String> known, int threshold) {
        try {
            String[] parts = signature.split(":");
            long bits = Long.parseUnsignedLong(parts[0], 16);
            int r = Integer.parseInt(parts[1].substring(0, 2), 16);
            int g = Integer.parseInt(parts[1].substring(2, 4), 16);
            int b = Integer.parseInt(parts[1].substring(4, 6), 16);
            for (String other : known) {
                String[] op = other.split(":");
                long ob = Long.parseUnsignedLong(op[0], 16);
                if (Long.bitCount(bits ^ ob) > threshold) continue;
                int or = Integer.parseInt(op[1].substring(0, 2), 16);
                int og = Integer.parseInt(op[1].substring(2, 4), 16);
                int ob2 = Integer.parseInt(op[1].substring(4, 6), 16);
                int diff = Math.max(Math.abs(r - or), Math.max(Math.abs(g - og), Math.abs(b - ob2)));
                if (diff <= 60) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    static boolean isUsableImage(File file) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), o);
        return o.outWidth > 0 && o.outHeight > 0;
    }

    /** Re-encode to JPEG: strips EXIF and changes the byte hash before upload. */
    static void reencode(File src, File dst, int maxSide, int quality) throws Exception {
        Bitmap bmp = BitmapFactory.decodeFile(src.getAbsolutePath());
        if (bmp == null) throw new Exception("图片解码失败");
        try {
            int w = bmp.getWidth(), h = bmp.getHeight();
            int max = Math.max(w, h);
            if (maxSide > 0 && max > maxSide) {
                float scale = (float) maxSide / (float) max;
                int nw = Math.max(1, Math.round(w * scale));
                int nh = Math.max(1, Math.round(h * scale));
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true);
                try {
                    writeJpeg(scaled, dst, quality);
                } finally {
                    if (scaled != bmp) scaled.recycle();
                }
            } else {
                writeJpeg(bmp, dst, quality);
            }
        } finally {
            bmp.recycle();
        }
    }

    private static void writeJpeg(Bitmap bmp, File dst, int quality) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (!bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos)) {
            throw new Exception("JPEG 编码失败");
        }
        try (FileOutputStream out = new FileOutputStream(dst)) {
            out.write(bos.toByteArray());
        }
    }
}
