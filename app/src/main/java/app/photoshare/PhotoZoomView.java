package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.MotionEvent;

import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView;
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageDecoder;
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder;

import java.util.function.IntConsumer;

final class PhotoZoomView extends SubsamplingScaleImageView {
    private final IntConsumer turnPage;
    private final float swipeDistance;
    private boolean canSwipe;
    private float touchX;
    private float touchY;

    PhotoZoomView(Context context, IntConsumer turnPage) {
        super(context);
        this.turnPage = turnPage;
        swipeDistance = 48 * getResources().getDisplayMetrics().density;
        setMinimumScaleType(SCALE_TYPE_CUSTOM);
        setMaxScale(4f);
        setDoubleTapZoomScale(1f);
        setDoubleTapZoomStyle(ZOOM_FOCUS_FIXED);
        setQuickScaleEnabled(false);
        setRegionDecoderFactory(() -> new SkiaImageRegionDecoder(Bitmap.Config.ARGB_8888));
        setBitmapDecoderFactory(() -> new SkiaImageDecoder(Bitmap.Config.ARGB_8888));
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int offset = 0;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                touchX = event.getX();
                touchY = event.getY();
                canSwipe = !isZoomed();
            }
            case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> canSwipe = false;
            case MotionEvent.ACTION_UP -> {
                float dx = event.getX() - touchX;
                float dy = event.getY() - touchY;
                if (canSwipe && !isZoomed() && Math.abs(dx) >= swipeDistance && Math.abs(dx) > 1.5f * Math.abs(dy)) {
                    offset = dx < 0 ? 1 : -1;
                }
                canSwipe = false;
            }
            default -> { }
        }
        boolean handled = super.onTouchEvent(event);
        if (offset != 0) turnPage.accept(offset);
        return handled;
    }

    @Override protected void onReady() {
        super.onReady();
        fitImage();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (isReady()) fitImage();
    }

    private void fitImage() {
        boolean sideways = getAppliedOrientation() == 90 || getAppliedOrientation() == 270;
        int imageWidth = sideways ? getSHeight() : getSWidth();
        int imageHeight = sideways ? getSWidth() : getSHeight();
        float fit = Math.min(1f, Math.min((float) getWidth() / imageWidth, (float) getHeight() / imageHeight));
        setMinScale(fit);
        resetScaleAndCenter();
    }

    boolean isZoomed() { return isReady() && getScale() - getMinScale() > 0.0001f; }

    void toggleActualSize() {
        if (!isReady()) return;
        animateScale(isZoomed() ? getMinScale() : 1f).withDuration(180).start();
    }
}
