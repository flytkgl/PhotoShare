package app.photoshare;

import android.content.Context;
import android.net.Uri;
import androidx.exifinterface.media.ExifInterface;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Capture parameters read from a photo's EXIF data, formatted as watermark text lines.
 * The first line carries camera and lens, the second focal length, aperture, shutter,
 * ISO and capture time; fields the photo lacks are dropped.
 */
final class ExifWatermark {
    static final String PREFIX = "exif:";
    static final String KEY = PREFIX + "params";
    // Bit order matches FIELD_NAMES; kept in sync with the field chooser dialog.
    static final int CAMERA = 1, LENS = 2, FOCAL = 4, APERTURE = 8, SHUTTER = 16, ISO = 32, DATE = 64;
    static final int ALL = CAMERA | LENS | FOCAL | APERTURE | SHUTTER | ISO | DATE;
    static final int DEFAULT = CAMERA | FOCAL | APERTURE | SHUTTER | ISO;
    static final String[] FIELD_NAMES = {"相机", "镜头", "焦距", "光圈", "快门", "感光度", "拍摄时间"};

    private ExifWatermark() {}

    static boolean is(String logo) { return logo != null && logo.startsWith(PREFIX); }

    /** Two formatted lines, or an empty array when the photo has no usable EXIF data. */
    static String[] lines(Context app, Uri uri, int fields) {
        List<String> head = new ArrayList<>(), tail = new ArrayList<>();
        if (uri != null && fields != 0 && (fields & ~ALL) == 0) {
            ExifInterface exif = open(app, uri);
            if (exif != null) {
                if ((fields & CAMERA) != 0) {
                    String make = trimmed(exif.getAttribute(ExifInterface.TAG_MAKE));
                    String model = trimmed(exif.getAttribute(ExifInterface.TAG_MODEL));
                    // Vendors repeat the brand inside the model; never print it twice.
                    if (make != null && model != null && model.startsWith(make)) head.add(model);
                    else {
                        if (make != null) head.add(make);
                        if (model != null) head.add(model);
                    }
                }
                if ((fields & LENS) != 0) {
                    String lens = trimmed(exif.getAttribute(ExifInterface.TAG_LENS_MODEL));
                    if (lens != null) head.add(lens);
                }
                if ((fields & FOCAL) != 0) {
                    int mm = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0);
                    if (mm <= 0) mm = Math.round(rational(exif, ExifInterface.TAG_FOCAL_LENGTH));
                    if (mm > 0) tail.add(mm + "mm");
                }
                if ((fields & APERTURE) != 0) {
                    float f = rational(exif, ExifInterface.TAG_F_NUMBER);
                    if (f > 0) tail.add("f/" + number(f));
                }
                if ((fields & SHUTTER) != 0) {
                    float t = rational(exif, ExifInterface.TAG_EXPOSURE_TIME);
                    if (t > 0) tail.add(t >= 0.999f ? Math.round(t) + "s" : "1/" + Math.round(1 / t) + "s");
                }
                if ((fields & ISO) != 0) {
                    int iso = exif.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, 0);
                    if (iso <= 0) iso = exif.getAttributeInt(ExifInterface.TAG_ISO_SPEED, 0);
                    if (iso > 0) tail.add("ISO" + iso);
                }
                if ((fields & DATE) != 0) {
                    String raw = trimmed(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
                    if (raw != null && raw.length() >= 16) {
                        try {
                            Date date = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).parse(raw);
                            if (date != null)
                                tail.add(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(date));
                        } catch (Exception ignored) {}
                    }
                }
            }
        }
        List<String> out = new ArrayList<>();
        if (!head.isEmpty()) out.add(String.join("  ", head));
        if (!tail.isEmpty()) out.add(String.join("  ", tail));
        return out.toArray(new String[0]);
    }

    private static ExifInterface open(Context app, Uri uri) {
        try (InputStream in = app.getContentResolver().openInputStream(uri)) {
            return in == null ? null : new ExifInterface(in);
        } catch (Exception ignored) { return null; }
    }

    private static String trimmed(String value) {
        if (value == null) return null;
        value = value.trim();
        return value.isEmpty() ? null : value;
    }

    /** Parses "num/den" rational attributes; plain integers are accepted too. */
    private static float rational(ExifInterface exif, String tag) {
        String raw = exif.getAttribute(tag);
        if (raw == null) return 0f;
        raw = raw.trim();
        int slash = raw.indexOf('/');
        try {
            if (slash < 0) return Float.parseFloat(raw);
            float num = Float.parseFloat(raw.substring(0, slash).trim());
            float den = Float.parseFloat(raw.substring(slash + 1).trim());
            return den == 0 ? 0f : num / den;
        } catch (NumberFormatException ignored) { return 0f; }
    }

    private static String number(float value) {
        return value == Math.round(value)
                ? String.valueOf(Math.round(value))
                : String.format(Locale.ROOT, "%.1f", value);
    }
}
