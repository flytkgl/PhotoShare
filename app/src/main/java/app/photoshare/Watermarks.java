package app.photoshare;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Private copies of imported watermark images plus the bundled built-in mark. */
final class Watermarks {
    static final String BUILTIN_PREFIX = "builtin:";
    static final String BUILTIN_MARK = BUILTIN_PREFIX + "photoshare";
    private static final String BUILTIN_NAME = "近享相册";
    private static final int MAX_BYTES = 24 * 1024 * 1024;
    private static final long MAX_PIXELS = 80_000_000L;
    private final Context app;
    private final File directory;
    private final SharedPreferences names;

    Watermarks(Context context) {
        app = context.getApplicationContext();
        directory = new File(app.getFilesDir(), "watermarks");
        names = app.getSharedPreferences("watermark_names", Context.MODE_PRIVATE);
    }

    boolean builtin(String key) {
        return key != null && key.startsWith(BUILTIN_PREFIX);
    }

    boolean imported(String key) {
        return key != null && key.matches("[0-9a-f]{64}");
    }

    String name(String key) {
        if (BUILTIN_MARK.equals(key)) return BUILTIN_NAME;
        if (builtin(key)) return "内置水印";
        if (imported(key)) return names.getString(key, "自定义水印");
        return "已选水印";
    }

    /** Built-in marks first, then imported images, in the same order as the thumbnail strip. */
    Map<String, String> entries() {
        Map<String, String> list = new LinkedHashMap<>();
        list.put(BUILTIN_MARK, BUILTIN_NAME);
        Map<String, String> imported = new TreeMap<>();
        for (String key : names.getAll().keySet()) {
            if (!imported(key) || names.getBoolean("hidden_" + key, false)) continue;
            imported.put(key, names.getString(key, "自定义水印"));
        }
        list.putAll(imported);
        return list;
    }

    void hide(String key) {
        if (imported(key)) names.edit().putBoolean("hidden_" + key, true).apply();
    }

    Bitmap load(String key) throws IOException {
        return load(key, 2048, 4_000_000L);
    }

    Bitmap load(String key, int longSide, long pixelLimit) throws IOException {
        if (key == null || key.isEmpty()) throw new IOException("水印标识无效");
        if (builtin(key)) return loadBuiltin(key, longSide, pixelLimit);
        if (imported(key)) {
            File file = new File(directory, key + ".img");
            if (!file.isFile()) throw new IOException("水印图片已丢失，请重新导入");
            return new Imaging(app).decode(Uri.fromFile(file), longSide, pixelLimit, false);
        }
        // Recipes saved before the watermark library existed reference the picked document directly.
        if (!key.startsWith("content://") && !key.startsWith("file://")) throw new IOException("水印标识无效");
        return new Imaging(app).decode(Uri.parse(key), longSide, pixelLimit, false);
    }

    String importImage(Uri uri) throws IOException {
        String title = uri.getLastPathSegment();
        try (Cursor row = app.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (row != null && row.moveToFirst() && !row.isNull(0)) title = row.getString(0);
        }
        if (title == null) title = "";
        title = title.substring(title.lastIndexOf('/') + 1).trim();
        int dot = title.lastIndexOf('.');
        if (dot > 0) title = title.substring(0, dot).trim();
        if (title.isEmpty()) title = "自定义水印";
        if (title.length() > 64) title = title.substring(0, 64);
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
            throw new IOException("无法创建水印目录");
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
        File temp = File.createTempFile("import-", ".tmp", directory);
        try {
            try (InputStream in = app.getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(temp)) {
                if (in == null) throw new IOException("无法打开水印图片");
                byte[] block = new byte[32768];
                int length = 0;
                for (int n; (n = in.read(block)) != -1; ) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    if ((length += n) > MAX_BYTES) throw new IOException("水印图片超过 24 MB");
                    digest.update(block, 0, n);
                    out.write(block, 0, n);
                }
                if (length == 0) throw new IOException("水印图片为空");
            }
            validate(temp);
            String id = String.format(Locale.ROOT, "%064x", new BigInteger(1, digest.digest()));
            File target = new File(directory, id + ".img");
            if (!target.isFile() && !temp.renameTo(target)) throw new IOException("无法保存水印，请检查存储空间");
            names.edit().putString(id, title).remove("hidden_" + id).apply();
            return id;
        } finally { if (temp.exists()) temp.delete(); }
    }

    private static void validate(File file) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("无法读取水印图片");
        if ((long) bounds.outWidth * bounds.outHeight > MAX_PIXELS) throw new IOException("水印图片尺寸过大");
        Bitmap probe = null;
        try {
            probe = BitmapFactory.decodeFile(file.getPath(), sample(bounds.outWidth, bounds.outHeight, 1024, 1024L * 1024));
            if (probe == null) throw new IOException("无法读取水印图片");
        } finally { if (probe != null) probe.recycle(); }
    }

    private Bitmap loadBuiltin(String key, int longSide, long pixelLimit) throws IOException {
        String mark = key.substring(BUILTIN_PREFIX.length());
        if (!mark.matches("[a-z0-9_-]+")) throw new IOException("水印标识无效");
        String path = "watermarks/" + mark + ".png";
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = app.getAssets().open(path)) {
            BitmapFactory.decodeStream(in, null, bounds);
        } catch (IOException missing) {
            throw new IOException("内置水印无法读取");
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("内置水印无法读取");
        try (InputStream in = app.getAssets().open(path)) {
            Bitmap b = BitmapFactory.decodeStream(in, null, sample(bounds.outWidth, bounds.outHeight, longSide, pixelLimit));
            if (b == null) throw new IOException("内置水印无法读取");
            return b;
        }
    }

    private static BitmapFactory.Options sample(int w, int h, int longSide, long pixelLimit) {
        double f = Math.min(1, Math.min(longSide / (double) Math.max(w, h), Math.sqrt(pixelLimit / ((double) w * h))));
        int step = 1;
        while (step * f < 1) step <<= 1;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = step;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inScaled = false;
        return options;
    }
}
