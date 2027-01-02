package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.RectF;
import androidx.exifinterface.media.ExifInterface;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Collections;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** EXIF capture-parameter watermark: field extraction, text drawing and recipe round trip. */
public class ExifWatermarkTest {

    @Test public void readsCameraApertureShutterIsoFocalAndDate() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File jpg = imageWithExif(app, true);
        String[] lines = ExifWatermark.lines(app, android.net.Uri.fromFile(jpg), ExifWatermark.ALL);
        assertEquals(2, lines.length);
        String dump = "L0=" + lines[0] + " | L1=" + lines[1];
        assertTrue(dump, lines[0].contains("ILCE-7M5"));
        assertTrue(dump, lines[0].contains("50mm") || lines[1].contains("50mm"));
        assertTrue(dump, lines[1].contains("f/1.8"));
        assertTrue(dump, lines[1].contains("1/250s"));
        assertTrue(dump, lines[1].contains("ISO200"));
        assertTrue(dump, lines[1].contains("2026-12-31 10:20"));
        // Brand is not repeated when the model already carries it.
        int brandCount = lines[0].split("SONY", -1).length - 1;
        assertEquals("lines[0]=" + lines[0] + " | lines[1]=" + lines[1], 1, brandCount);
    }

    @Test public void missingFieldsDropOutAndEmptyExifYieldsNoLines() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File jpg = imageWithExif(app, false);
        String[] lines = ExifWatermark.lines(app, android.net.Uri.fromFile(jpg), ExifWatermark.DEFAULT);
        assertEquals(2, lines.length);
        // Partial EXIF: focal length, aperture and shutter survive, ISO and date drop out.
        assertTrue(lines[0].contains("ILCE-7M5"));
        assertTrue(lines[1].contains("1/250s"));
        assertTrue(!lines[1].contains("ISO") && !lines[1].contains("2026"));
        File plain = plainImage(app);
        assertEquals(0, ExifWatermark.lines(app, android.net.Uri.fromFile(plain), ExifWatermark.ALL).length);
    }

    @Test public void textWatermarkDrawsIntoTheCanvasAndReturnsItsBox() {
        Bitmap out = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.WHITE);
        Recipe p = new Recipe();
        p.mark = true;
        p.logo = ExifWatermark.KEY;
        p.wx = 1;
        p.wy = 1;
        p.size = 24;
        p.opacity = 100;
        RectF box = p.watermark(c, new RectF(0, 0, 400, 300), null,
                new String[]{"SONY ILCE-7M5", "50mm f/1.8 1/250s ISO200"});
        assertNotNull(box);
        assertTrue(box.right <= 400 && box.bottom <= 300);
        int inked = 0;
        for (int y = (int) box.top; y < box.bottom; y++)
            for (int x = (int) box.left; x < box.right; x++)
                if (Color.blue(out.getPixel(x, y)) < 250) inked++;
        assertTrue(inked > 0);
        // No lines (photo without EXIF): nothing drawn, no box.
        assertNull(p.watermark(c, new RectF(0, 0, 400, 300), null, new String[0]));
        // Image watermark with a null image still ignores the exif path cleanly.
        Recipe imageRecipe = new Recipe();
        imageRecipe.mark = true;
        imageRecipe.logo = "builtin:photoshare";
        assertNull(imageRecipe.watermark(c, new RectF(0, 0, 400, 300), null, null));
    }

    @Test public void exifFieldMaskSurvivesRecipeRoundTrip() throws Exception {
        Recipe p = new Recipe();
        p.mark = true;
        p.logo = ExifWatermark.KEY;
        p.exif = ExifWatermark.CAMERA | ExifWatermark.DATE;
        Recipe restored = Recipe.parse(p.json());
        assertEquals(p.exif, restored.exif);
        assertEquals(p.logo, restored.logo);
        assertTrue(restored.mark);
        // Unknown or empty masks fall back to the default selection.
        String json = new Recipe().json();
        Recipe legacy = Recipe.parse(json.substring(0, json.length() - 1) + ",\"exif\":0}");
        assertEquals(ExifWatermark.DEFAULT, legacy.exif);
    }

    private File imageWithExif(Context app, boolean full) throws Exception {
        Bitmap b = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888);
        new Canvas(b).drawColor(0xff808080);
        File jpg = new File(app.getCacheDir(), "exif-" + (full ? "full" : "partial") + ".jpg");
        try (FileOutputStream stream = new FileOutputStream(jpg)) {
            b.compress(Bitmap.CompressFormat.JPEG, 90, stream);
        }
        ExifInterface exif = new ExifInterface(jpg.getPath());
        exif.setAttribute(ExifInterface.TAG_MAKE, "SONY");
        exif.setAttribute(ExifInterface.TAG_MODEL, "SONY ILCE-7M5");
        exif.setAttribute(ExifInterface.TAG_F_NUMBER, "18/10");
        exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, "1/250");
        exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "50/1");
        exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, "50");
        if (full) exif.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, "200");
        if (full) exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:12:31 10:20:30");
        exif.saveAttributes();
        return jpg;
    }

    private File plainImage(Context app) throws Exception {
        Bitmap b = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888);
        new Canvas(b).drawColor(0xff808080);
        File jpg = new File(app.getCacheDir(), "exif-plain.jpg");
        try (FileOutputStream stream = new FileOutputStream(jpg)) {
            b.compress(Bitmap.CompressFormat.JPEG, 90, stream);
        }
        return jpg;
    }
}
