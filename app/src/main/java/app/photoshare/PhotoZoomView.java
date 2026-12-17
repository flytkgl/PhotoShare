package app.photoshare;

import android.content.Context;
import android.graphics.Bitmap;

import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView;
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageDecoder;
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder;

final class PhotoZoomView extends SubsamplingScaleImageView {
    PhotoZoomView(Context context) {
        super(context);
        setMinimumScaleType(SCALE_TYPE_CUSTOM);
        setMaxScale(4f);
        setDoubleTapZoomScale(1f);
        setDoubleTapZoomStyle(ZOOM_FOCUS_FIXED);
        setQuickScaleEnabled(false);
        setRegionDecoderFactory(() -> new SkiaImageRegionDecoder(Bitmap.Config.ARGB_8888));
        setBitmapDecoderFactory(() -> new SkiaImageDecoder(Bitmap.Config.ARGB_8888));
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
