package app.photoshare;

import static app.photoshare.MainActivity.*;

import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.exifinterface.media.ExifInterface;

import com.davemorrissey.labs.subscaleview.ImageSource;
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Full-screen single photo viewer opened from the review grid or the delivery list. */
final class PhotoPreview {
    private final AlbumWorkbench bench;
    private final MainActivity activity;
    private final Dialog dialog;
    private final FrameLayout canvas;
    private final LinearLayout toolbar;
    private final LinearLayout footer;
    private final TextView title;
    private final TextView position;
    private final TextView status;
    private final TextView zoom;
    private TextView editButton, version, withdrawButton;
    private boolean polished;
    private final AlbumStore.Album album;
    private final List<Photo> photos;
    private final TextView delete;
    private final boolean merged;
    private WindowInsetsControllerCompat systemBars;
    private PhotoZoomView image;
    private int index;

    PhotoPreview(AlbumWorkbench bench, AlbumStore.Album album, List<Photo> photos, int index, boolean allowDelete) {
        this.bench = bench;
        this.activity = bench.activity;
        this.album = album;
        this.photos = photos;
        this.index = index;
        this.dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        this.canvas = new FrameLayout(activity);
        this.toolbar = activity.row();
        this.footer = activity.column();
        this.title = activity.text("", 16, TEXT, true);
        this.position = activity.text("", 12, MUTED, false);
        this.status = activity.text("", 14, MUTED, false);
        polished = allowDelete && bench.edits.image(currentPhoto()) != null;
        merged = allowDelete && bench.filters.format == 0;
        zoom = activity.compactButton("100%", false, v -> image.toggleActualSize());
        delete = allowDelete ? activity.compactButton("删除", false,
                v -> chooseFilesToDelete()) : null;
    }

    private void chooseFilesToDelete() {
        Photo photo = currentPhoto();
        if (!AlbumMedia.hasWriteGrant(activity.getContentResolver(), album.folder())) {
            activity.toast("文件夹只读，请先重新授权写入权限。");
            return;
        }
        EditStore.Edit edit = bench.edits.edit(photo);
        if (edit != null && edit.pending()) {
            activity.toast("这张照片正在生成成片，请稍后再删除。");
            return;
        }
        List<Photo> files = new ArrayList<>();
        files.add(photo);
        if (photo.partner() != null) files.add(photo.partner());
        Photo output = bench.edits.image(photo);
        if (output != null) files.add(output);
        String[] names = new String[files.size()];
        boolean[] checked = new boolean[files.size()];
        for (int i = 0; i < files.size(); i++) {
            Photo file = files.get(i);
            names[i] = file.finished() ? "成片 · " + file.name() : file.name();
            checked[i] = true;
        }
        AlertDialog confirm = new AlertDialog.Builder(activity).setTitle("删除选中的文件？")
                .setMultiChoiceItems(names, checked, (choice, i, selected) -> {
                    checked[i] = selected;
                    boolean any = false;
                    for (boolean on : checked) any |= on;
                    ((AlertDialog) choice).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(any);
                })
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (choice, which) -> {
                    List<Photo> selected = new ArrayList<>();
                    for (int i = 0; i < files.size(); i++) if (checked[i]) selected.add(files.get(i));
                    if (output != null && selected.contains(photo.previewSource()) && !selected.contains(output)) {
                        new AlertDialog.Builder(activity).setTitle("删除原片并保留成片？")
                                .setMessage("成片会保留在「" + EditStore.SUBDIR + "」文件夹，但会从网页下架，无法再从这张原片继续修图。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("删除原片", (d, n) -> deleteFiles(photo, selected)).show();
                    } else deleteFiles(photo, selected);
                }).show();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(ERROR);
    }

    private void deleteFiles(Photo source, List<Photo> selected) {
        if (selected.isEmpty()) return;
        delete.setEnabled(false);
        bench.work.execute(() -> {
            List<String> failed = new ArrayList<>();
            for (Photo file : selected) {
                try {
                    boolean removed = file.finished()
                            ? EditStore.get(activity).deleteOutput(activity.getContentResolver(), album, source, file)
                            : AlbumMedia.delete(activity.getContentResolver(), album.folder(), file);
                    if (removed) continue;
                } catch (IOException | RuntimeException unavailable) {
                    // A document may have moved or been replaced since the dialog opened.
                }
                failed.add(file.finished() ? "成片" : file.name());
            }
            AlbumSignals.folderChanged(album.folder());
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed()) return;
                if (failed.size() == selected.size()) delete.setEnabled(true);
                else dialog.dismiss();
                if (!failed.isEmpty()) activity.toast("未能删除：" + String.join("、", failed));
            });
        });
    }

    void show() {
        FrameLayout layout = new FrameLayout(activity);
        layout.setBackgroundColor(BG);
        canvas.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        layout.addView(canvas, new FrameLayout.LayoutParams(-1, -1));

        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        toolbar.addView(bench.backButton("关闭预览", v -> dialog.dismiss()));
        title.setTextSize(14);
        toolbar.addView(title, activity.weighted(0));
        if (photos.size() > 1) toolbar.addView(position);
        LinearLayout.LayoutParams zoomSize = new LinearLayout.LayoutParams(-2, -2);
        zoomSize.setMarginStart(activity.dp(8));
        toolbar.addView(zoom, zoomSize);

        if (delete != null) {
            addRatingControls();
            LinearLayout editRow = activity.row();
            editButton = activity.compactButton("修图", true, v -> {
                Photo master = currentPhoto().previewSource();
                if (bench.folder == null || !bench.folder.writable()) {
                    activity.toast("请先在编辑相册中重新授权可写文件夹");
                    return;
                }
                if (master.format() == PhotoNames.Format.RAW) {
                    activity.toast("单独 RAW 请先转成 JPG 再修图，原片仍可下载");
                    return;
                }
                dialog.dismiss();
                activity.startActivity(Editor.edit(activity, album, master));
            });
            version = activity.compactButton("", false, v -> { polished = !polished; loadPhoto(); });
            withdrawButton = activity.compactButton("撤回成片", false, v -> bench.changePublication(album, currentPhoto(), dialog));
            editRow.addView(editButton, activity.weighted(0));
            editRow.addView(version, activity.weighted(4));
            editRow.addView(withdrawButton, activity.weighted(4));
            activity.add(footer, editRow, 4);
        }
        toolbar.setBackgroundColor(0xec000000);
        footer.setBackgroundColor(SURFACE);
        layout.addView(toolbar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        if (delete != null) {
            layout.addView(footer, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        }
        padControls(0, 0, 0, 0);
        ViewCompat.setOnApplyWindowInsetsListener(layout, (view, insets) -> {
            var safe = insets.getInsetsIgnoringVisibility(
                    WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.systemBars());
            padControls(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });

        dialog.setContentView(layout);
        dialog.setOnDismissListener(ignored -> {
            releaseImage();
            if (bench.photoDialog == dialog) {
                bench.photoDialog = null;
                bench.updatePreviewRating = null;
                bench.updatePreviewEdit = null;
            }
        });
        if (delete != null) bench.updatePreviewEdit = () -> {
            polished = bench.edits.image(currentPhoto()) != null;
            loadPhoto();
        };
        bench.photoDialog = dialog;
        dialog.show();
        systemBars = configurePreviewWindow(dialog.getWindow());
        setControlsVisible(true);
        ViewCompat.requestApplyInsets(layout);
        bench.updateShareScreen();
        loadPhoto();
    }

    private void setControlsVisible(boolean visible) {
        toolbar.setVisibility(visible ? View.VISIBLE : View.GONE);
        footer.setVisibility(visible ? View.VISIBLE : View.GONE);
        int bars = WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.navigationBars();
        if (visible) systemBars.show(bars);
        else systemBars.hide(bars);
    }

    private void padControls(int left, int top, int right, int bottom) {
        int side = activity.dp(8);
        int vertical = activity.dp(4);
        toolbar.setPadding(left + side, top + vertical, right + side, vertical);
        footer.setPadding(left + side, vertical, right + side, bottom + vertical);
    }

    private Photo currentPhoto() { return photos.get(index); }

    private void turnPage(int offset) {
        int next = index + offset;
        if (next < 0 || next >= photos.size() || (delete != null && !delete.isEnabled())) return;
        index = next;
        polished = delete != null && bench.edits.image(currentPhoto()) != null;
        loadPhoto();
    }

    private void releaseImage() {
        if (image == null) return;
        image.setOnClickListener(null);
        image.setOnStateChangedListener(null);
        image.setOnImageEventListener(null);
        image.recycle();
        canvas.removeView(image);
        image = null;
    }

    private void loadPhoto() {
        releaseImage();
        Photo photo = currentPhoto();
        String filename = photo.finished() ? "成片 · " + photo.name() : merged && photo.partner() != null ? "RAW+JPG · " + photo.name() : photo.name();
        title.setText(photo.pairedRaw() ? filename + " · JPG 预览" : filename);
        if (editButton != null) {
            EditStore.Edit edit = bench.edits.edit(photo);
            Photo output = bench.edits.image(photo);
            if (output == null) polished = false;
            editButton.setText(edit == null ? "修图" : "继续修图");
            editButton.setEnabled(edit == null || !edit.pending());
            version.setVisibility(output == null ? View.GONE : View.VISIBLE);
            version.setText(polished ? "看原片" : "看成片");
            withdrawButton.setVisibility(edit != null && output != null ? View.VISIBLE : View.GONE);
            withdrawButton.setText(edit != null && edit.visible() ? "撤回成片" : "重新发布");
            withdrawButton.setEnabled(edit != null && !edit.pending());
            if (edit != null) title.setText((polished ? "成片" : "原片") + " · " + bench.editLabel(photo) + " · " + filename);
        }
        position.setText((index + 1) + " / " + photos.size());
        status.setText("正在打开照片…");
        status.setVisibility(View.VISIBLE);
        zoom.setText("100%");
        zoom.setEnabled(false);
        if (delete != null) bench.updatePreviewRating.run();

        PhotoZoomView page = new PhotoZoomView(activity, this::turnPage);
        page.setOnClickListener(v -> {
            setControlsVisible(toolbar.getVisibility() != View.VISIBLE);
            describePhoto(page, photo);
        });
        describePhoto(page, photo);
        image = page;
        canvas.addView(page, 0, new FrameLayout.LayoutParams(-1, -1));
        loadImage(polished && bench.edits.image(photo) != null ? bench.edits.image(photo) : photo.previewSource(), page);
    }

    private void describePhoto(PhotoZoomView page, Photo photo) {
        page.setContentDescription(photo.name() + (toolbar.getVisibility() == View.VISIBLE
                ? "，点按隐藏控件" : "，点按显示控件"));
    }

    private boolean isCurrent(PhotoZoomView page) {
        return page == image && dialog.isShowing() && !activity.isDestroyed();
    }

    private void loadImage(Photo photo, PhotoZoomView page) {
        Runnable updateZoom = () -> {
            if (!isCurrent(page)) return;
            zoom.setText(page.isZoomed() ? "适应屏幕" : "100%");
            zoom.setEnabled(page.isReady() && (page.isZoomed() || page.getMinScale() < 1f));
        };
        page.setOnStateChangedListener(new SubsamplingScaleImageView.DefaultOnStateChangedListener() {
            @Override public void onScaleChanged(float scale, int origin) { updateZoom.run(); }
        });

        class Loader extends SubsamplingScaleImageView.DefaultOnImageEventListener {
            private boolean usingPreview;

            @Override public void onReady() {
                if (!isCurrent(page)) return;
                status.setVisibility(View.GONE);
                page.postOnAnimation(updateZoom);
            }

            @Override public void onImageLoadError(Exception failure) { fallback(); }

            @Override public void onTileLoadError(Exception failure) { fallback(); }

            void fallback() {
                if (!isCurrent(page) || usingPreview) return;
                usingPreview = true;
                page.recycle();
                zoom.setEnabled(false);
                status.setVisibility(View.VISIBLE);
                bench.work.execute(() -> {
                    Bitmap bitmap = Thumbnails.decode(photo, 2048);
                    activity.runOnUiThread(() -> {
                        if (!isCurrent(page)) {
                            if (bitmap != null) bitmap.recycle();
                            return;
                        }
                        if (bitmap == null) status.setText("照片无法预览，可能已移动或格式不受支持。");
                        else {
                            page.setOrientation(SubsamplingScaleImageView.ORIENTATION_0);
                            page.setImage(ImageSource.bitmap(bitmap));
                        }
                    });
                });
            }
        }

        Loader loader = new Loader();
        page.setOnImageEventListener(loader);
        Uri file = AlbumMedia.photoDocument(album.folder(), photo);
        bench.work.execute(() -> {
            int degrees;
            try {
                degrees = switch (AlbumMedia.orientation(activity.getContentResolver(), file)) {
                    case ExifInterface.ORIENTATION_ROTATE_90 -> 90;
                    case ExifInterface.ORIENTATION_ROTATE_180 -> 180;
                    case ExifInterface.ORIENTATION_ROTATE_270 -> 270;
                    case ExifInterface.ORIENTATION_FLIP_HORIZONTAL, ExifInterface.ORIENTATION_FLIP_VERTICAL,
                         ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE -> -1;
                    default -> 0;
                };
            } catch (RuntimeException inaccessible) {
                degrees = -1;
            }
            int originalRotation = degrees;
            activity.runOnUiThread(() -> {
                if (!isCurrent(page)) return;
                if (originalRotation < 0) loader.fallback();
                else {
                    page.setOrientation(originalRotation);
                    page.setImage(ImageSource.uri(file));
                }
            });
        });
    }

    private void addRatingControls() {
        LinearLayout row = activity.row();
        List<TextView> stars = new ArrayList<>();
        for (int value = 1; value <= 5; value++) {
            int score = value;
            TextView star = activity.toolButton("☆", "评为 " + score + " 星", v -> bench.setRating(album, currentPhoto(), score));
            star.setTextSize(21);
            stars.add(star);
            row.addView(star, activity.weighted(0));
        }
        TextView clear = activity.toolButton("×", "清除星级", v -> bench.setRating(album, currentPhoto(), 0));
        clear.setTextSize(21);
        clear.setTextColor(MUTED);
        row.addView(clear, activity.weighted(0));
        delete.setTextSize(13);
        delete.setPadding(0, 0, 0, 0);
        delete.setTextColor(ERROR);
        delete.setContentDescription("删除照片");
        LinearLayout.LayoutParams deleteSize = new LinearLayout.LayoutParams(activity.dp(48), -2);
        deleteSize.setMarginStart(activity.dp(4));
        row.addView(delete, deleteSize);
        activity.add(footer, row, 0);
        bench.updatePreviewRating = () -> {
            int score = bench.ratings.stars(currentPhoto());
            for (int index = 0; index < stars.size(); index++) {
                TextView star = stars.get(index);
                star.setText(index < score ? "★" : "☆");
                star.setTextColor(index < score ? ACCENT : MUTED);
                star.setSelected(index + 1 == score);
            }
            clear.setEnabled(score != 0);
            clear.setAlpha(score == 0 ? .35f : 1f);
        };
    }

    private static WindowInsetsControllerCompat configurePreviewWindow(Window window) {
        window.setLayout(-1, -1);
        if (Build.VERSION.SDK_INT >= 28) {
            var params = window.getAttributes();
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(params);
        }
        WindowCompat.setDecorFitsSystemWindows(window, false);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, window.getDecorView());
        controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        controller.setAppearanceLightStatusBars(false);
        controller.setAppearanceLightNavigationBars(false);
        return controller;
    }
}
