package app.photoshare;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.util.LruCache;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Decodes and caches the small thumbnails shown in the review grid and delivery list. */
final class Thumbnails {
    private record Key(String photo, long date, long bytes) {}

    private final MainActivity activity;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final LruCache<Key, Bitmap> cache = new LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(Key key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private volatile int generation;

    Thumbnails(MainActivity activity) {
        this.activity = activity;
    }

    int generation() {
        return generation;
    }

    /** Discards pending decodes and lets views from the previous render ignore late results. */
    void invalidate() {
        generation++;
    }

    void shutdown() {
        pool.shutdownNow();
    }

    FrameLayout frame(ImageView image) {
        FrameLayout cover = new FrameLayout(activity);
        cover.setBackground(activity.shape(MainActivity.SURFACE, Color.TRANSPARENT, 7));
        cover.setClipToOutline(true);
        cover.addView(image, new FrameLayout.LayoutParams(-1, -1));
        return cover;
    }

    ImageView newImage() {
        ImageView image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        reset(image);
        return image;
    }

    void reset(ImageView image) {
        image.setTag(null);
        image.setImageResource(R.drawable.ic_album);
        image.setAlpha(.35f);
    }

    void load(Photo file, int generation, ImageView image) {
        Photo photo = file.previewSource();
        Key key = new Key(photo.key(), photo.date(), photo.size());
        image.setTag(key);
        Bitmap cached = cache.get(key);
        if (cached != null) {
            show(image, cached);
            return;
        }
        pool.execute(() -> {
            if (generation != this.generation) return;
            Bitmap bitmap = decode(photo, 380);
            if (bitmap == null) return;
            cache.put(key, bitmap);
            activity.runOnUiThread(() -> {
                if (generation == this.generation && key.equals(image.getTag()) && !activity.isDestroyed()) {
                    show(image, bitmap);
                }
            });
        });
    }

    private void show(ImageView view, Bitmap bitmap) {
        view.setAlpha(1f);
        view.setImageBitmap(bitmap);
    }

    static Bitmap decode(Photo photo, int edge) {
        try {
            byte[] bytes = photo.preview().render(edge);
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }
}
