package app.photoshare;

import static app.photoshare.MainActivity.*;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.exifinterface.media.ExifInterface;

import com.davemorrissey.labs.subscaleview.ImageSource;
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView;

import java.io.IOException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class AlbumWorkbench {
    private enum Tab { SHOOT, REVIEW, DELIVERED }
    private record FolderState(String name, boolean writable, List<Photo> photos, String error) {}
    private record ThumbKey(String photo, long date, long bytes) {}
    private static final int PHOTO_PAGE = 36;
    private static final int DELIVERY_PAGE = 50;

    private final MainActivity activity;
    private final AlbumStore store;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newFixedThreadPool(2);
    private final LruCache<ThumbKey, Bitmap> thumbs = new LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(ThumbKey key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };

    private String id;
    private Tab tab = Tab.SHOOT;
    private FolderState folder;
    private List<DeliveryStore.Item> delivery = Collections.emptyList();
    private boolean deliveryError;
    private int photoLimit = PHOTO_PAGE;
    private int deliveryLimit = DELIVERY_PAGE;
    private int loadGeneration;
    private volatile int renderGeneration;
    private boolean listening;
    private boolean cameraRequested;
    private AlertDialog photoDialog;
    private ReviewGrid reviewGrid;

    private final Runnable cameraChanged = this::cameraUpdated;
    private final Consumer<AlbumSignals.Change> albumChanged = this::filesChanged;

    AlbumWorkbench(MainActivity activity, AlbumStore store, Bundle saved) {
        this.activity = activity;
        this.store = store;
        if (saved != null) {
            id = saved.getString("workspaceAlbum");
            tab = Tab.valueOf(saved.getString("workspaceTab", Tab.SHOOT.name()));
            photoLimit = saved.getInt("workspacePhotoLimit", PHOTO_PAGE);
        }
    }

    String albumId() { return id; }

    void save(Bundle bundle) {
        bundle.putString("workspaceAlbum", id);
        bundle.putString("workspaceTab", tab.name());
        bundle.putInt("workspacePhotoLimit", photoLimit);
    }

    void start() {
        listening = true;
        CameraService.observe(cameraChanged);
        AlbumSignals.observe(albumChanged);
        cameraRequested = false;
        refresh();
    }

    void stop() {
        listening = false;
        CameraService.unobserve(cameraChanged);
        AlbumSignals.unobserve(albumChanged);
    }

    void destroy() {
        if (photoDialog != null) photoDialog.dismiss();
        renderGeneration++;
        work.shutdownNow();
        images.shutdownNow();
    }

    void setAlbum(String albumId) {
        id = albumId;
        tab = Tab.SHOOT;
        folder = null;
        delivery = Collections.emptyList();
        deliveryError = false;
        photoLimit = PHOTO_PAGE;
        deliveryLimit = DELIVERY_PAGE;
        loadGeneration++;
        renderGeneration++;
        if (listening) refresh();
    }

    private void filesChanged(AlbumSignals.Change change) {
        AlbumStore.Album album = store.find(id);
        if (album == null) return;
        if (id.equals(change.deliveredAlbum()) || AlbumMedia.folderIdentity(album.folder()).equals(change.folder())) refresh();
    }

    private void cameraUpdated() {
        cameraRequested = false;
        if (id != null) activity.render();
    }

    private void refresh() {
        AlbumStore.Album album = store.find(id);
        if (album == null) return;
        int request = ++loadGeneration;
        work.execute(() -> {
            FolderState details;
            try {
                var resolver = activity.getContentResolver();
                details = new FolderState(AlbumMedia.folderName(resolver, album.folder()),
                        AlbumMedia.hasWriteGrant(resolver, album.folder()), AlbumMedia.scan(resolver, album.folder()), null);
            } catch (IOException | RuntimeException inaccessible) {
                details = new FolderState("相册文件夹", false, Collections.emptyList(), "无法读取文件夹，请重新选择或授权。");
            }
            List<DeliveryStore.Item> history;
            boolean failed;
            try {
                history = DeliveryStore.get(activity).list(album.id());
                failed = false;
            } catch (RuntimeException unavailable) {
                history = Collections.emptyList();
                failed = true;
            }
            FolderState newFolder = details;
            List<DeliveryStore.Item> newHistory = history;
            boolean error = failed;
            activity.runOnUiThread(() -> {
                if (!listening || request != loadGeneration || activity.isDestroyed()) return;
                folder = newFolder;
                delivery = newHistory;
                deliveryError = error;
                activity.render();
            });
        });
    }

    boolean render(LinearLayout screen) {
        reviewGrid = null;
        AlbumStore.Album album = store.find(id);
        if (album == null) return false;
        int generation = ++renderGeneration;
        CameraService.State camera = CameraService.state();
        ShareService.State share = ShareService.state(album.id());

        LinearLayout toolbar = activity.row();
        toolbar.addView(activity.button("‹ 相册", false, v -> activity.openAlbum(null)));
        toolbar.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));
        toolbar.addView(activity.button("编辑", false, v -> activity.editAlbum(album)));
        TextView shareButton = activity.button(share.active() ? "分享中" : "分享", true,
                v -> activity.sharing(album));
        LinearLayout.LayoutParams spaced = new LinearLayout.LayoutParams(-2, -2);
        spaced.leftMargin = activity.dp(8);
        toolbar.addView(shareButton, spaced);
        activity.add(screen, toolbar, 0);

        TextView name = activity.text(album.name(), 29, TEXT, true);
        if (Build.VERSION.SDK_INT >= 28) name.setAccessibilityHeading(true);
        activity.add(screen, name, 18);
        if (folder != null) activity.add(screen, activity.text("文件夹  ·  " + folder.name(), 14, MUTED, false), 5);
        if (share.error() != null) {
            activity.add(screen, activity.text(share.error(), 14, ERROR, false), 10);
        }

        LinearLayout tabs = activity.row();
        addTab(tabs, Tab.SHOOT, "拍摄", album.id().equals(camera.album()) && camera.active()
                ? Integer.toString(camera.received()) : null);
        addTab(tabs, Tab.REVIEW, "选片", folder == null ? null : Integer.toString(folder.photos().size()));
        addTab(tabs, Tab.DELIVERED, "已交付", folder == null ? null : Integer.toString(delivery.size()));
        activity.add(screen, tabs, 20);
        switch (tab) {
            case SHOOT -> showCamera(screen, album, camera);
            case REVIEW -> showPhotos(screen, album, generation);
            case DELIVERED -> showDelivery(screen, album, generation);
        }
        return true;
    }

    void onViewportChanged(int top, int height, int contentHeight) {
        if (!listening || reviewGrid == null) return;
        int bottom = top + height;
        reviewGrid.loadThumbnails(top, bottom);
        if (contentHeight - bottom < Math.max(height / 2, activity.dp(220)) && reviewGrid.hasMore()) {
            reviewGrid.appendThrough(photoLimit + PHOTO_PAGE);
        }
    }

    private void addTab(LinearLayout group, Tab value, String label, String count) {
        String title = count == null ? label : label + " " + count;
        TextView button = activity.button(title, value == tab, v -> {
            tab = value;
            activity.renderFromTop();
        });
        button.setPadding(activity.dp(5), 0, activity.dp(5), 0);
        button.setSelected(value == tab);
        group.addView(button, activity.weighted(group.getChildCount() == 0 ? 0 : 6));
    }

    private void showCamera(LinearLayout screen, AlbumStore.Album album, CameraService.State camera) {
        CameraProfile profile = CameraProfile.load(activity);
        boolean own = album.id().equals(camera.album());
        boolean active = own && camera.active();
        boolean pending = album.id().equals(camera.pendingAlbum());
        LinearLayout panel = activity.card();
        activity.add(panel, activity.text("相机 FTP", 21, TEXT, true), 0);
        if (profile == null) {
            activity.add(panel, activity.text("添加相机后，所有相册共用这套 FTP 参数。启动 FTP 的相册会接收照片。",
                    14, MUTED, false), 8);
            activity.add(panel, activity.button("＋ 添加相机", true, v -> editCamera(null)), 14);
            activity.add(screen, panel, 14);
            return;
        }

        String status = "FTP 已停止";
        if (pending) {
            status = "等待切换收图目录";
        } else if (active) {
            status = camera.host() == null ? "正在启动 FTP…" : camera.connected() > 0
                    ? "已连接 " + camera.connected() + " 台设备" : "等待相机连接";
        } else if (camera.active()) {
            AlbumStore.Album target = store.find(camera.album());
            status = target == null ? "其他相册正在收图" : "「" + target.name() + "」正在收图";
        }
        activity.add(panel, activity.text(profile.name() + "  ·  " + status, 14, active || pending ? GREEN : MUTED, true), 7);
        if (pending) {
            activity.add(panel, activity.text("正在上传的照片会先存入原相册，随后切到这里。", 14, MUTED, false), 8);
        } else if (active && camera.pendingAlbum() != null) {
            AlbumStore.Album target = store.find(camera.pendingAlbum());
            if (target != null) activity.add(panel, activity.text("本次上传结束后会切换到「" + target.name() + "」。",
                    14, MUTED, false), 8);
        }
        if (album.id().equals(camera.errorAlbum()) && camera.error() != null) {
            activity.add(panel, activity.text(camera.error(), 14, ERROR, false), 10);
        }
        if (folder != null && !folder.writable()) {
            activity.add(panel, activity.text("当前文件夹为只读。请编辑相册并重新授予文件夹访问权限。", 14, ERROR, false), 10);
        }

        activity.add(panel, activity.text("1. 让相机和手机连接同一个 Wi-Fi，或让相机连接手机热点。", 14, MUTED, false), 15);
        activity.add(panel, activity.text("2. 在相机中新增 FTP 服务器，填写以下参数。", 14, MUTED, false), 7);
        addSetting(panel, "服务器地址", camera.host() != null ? camera.host() : "启动 FTP 后显示");
        addSetting(panel, "端口", Integer.toString(profile.port()));
        addSetting(panel, "用户名", profile.username());
        addSetting(panel, "密码", profile.password());
        addSetting(panel, "目标目录", "/");
        activity.add(panel, activity.text("开启被动模式，目标目录填 /，关闭相机的自动创建子目录。", 13, MUTED, false), 9);

        if (active && camera.last() != null) {
            activity.add(panel, activity.text("最新收图  ·  " + camera.last(), 14, GREEN, true), 13);
        }
        LinearLayout actions = activity.row();
        actions.addView(activity.button("编辑相机", false, v -> editCamera(profile)), activity.weighted(0));
        TextView start = activity.button(active ? "停止 FTP" : pending ? "等待切换…" : "启动 FTP", !active, v -> {
            if (active) CameraService.stop(activity);
            else startCamera(album);
        });
        start.setEnabled(!cameraRequested && !pending);
        actions.addView(start, activity.weighted(8));
        activity.add(panel, actions, 14);
        if (camera.host() != null) {
            activity.add(panel, activity.button("复制连接参数", false, v -> activity.copy("FTP 参数",
                    "地址 " + camera.host() + "\n端口 " + profile.port() + "\n用户名 " + profile.username()
                            + "\n密码 " + profile.password() + "\n目标目录 /")), 8);
        }
        if (active && camera.host() != null) activity.addPowerHelp(panel);
        activity.add(screen, panel, 14);
    }

    private void addSetting(LinearLayout panel, String label, String value) {
        LinearLayout line = activity.row();
        TextView key = activity.text(label, 14, MUTED, false);
        line.addView(key, new LinearLayout.LayoutParams(activity.dp(86), -2));
        TextView content = activity.text(value, 15, TEXT, true);
        content.setTextIsSelectable(true);
        line.addView(content, activity.weighted(0));
        activity.add(panel, line, 8);
    }

    private void editCamera(CameraProfile existing) {
        CameraProfile profile = existing == null ? CameraProfile.defaults() : existing;
        LinearLayout panel = activity.column();
        panel.setPadding(activity.dp(20), activity.dp(6), activity.dp(20), 0);
        activity.add(panel, activity.text(CameraService.state().active()
                        ? "所有相册共用此配置。修改连接参数会停止当前的 FTP 收图。"
                        : "所有相册共用此配置。", 13, MUTED, false), 4);
        EditText name = field(panel, "相机名称", 34, InputType.TYPE_CLASS_TEXT, profile.name());
        EditText port = field(panel, "端口", 5, InputType.TYPE_CLASS_NUMBER, Integer.toString(profile.port()));
        EditText user = field(panel, "用户名", 24, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, profile.username());
        EditText password = field(panel, "密码", 32, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, profile.password());
        ScrollView holder = new ScrollView(activity);
        holder.addView(panel);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(existing == null ? "添加相机" : "编辑相机")
                .setView(holder).setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String label = name.getText().toString().trim();
            String login = user.getText().toString().trim();
            String secret = password.getText().toString();
            String portText = port.getText().toString();
            int number = portText.matches("[0-9]{1,5}") ? Integer.parseInt(portText) : 0;
            if (label.isEmpty()) { name.setError("请输入相机名称"); return; }
            if (number < 1024 || number > 65535) { port.setError("请输入 1024–65535 之间的端口"); return; }
            if (!login.matches("[A-Za-z0-9._-]{1,24}")) { user.setError("请使用字母、数字、点、下划线或短横线"); return; }
            if (!secret.matches("[!-~]{6,32}")) { password.setError("请输入 6–32 个英文字母、数字或符号"); return; }
            CameraProfile next = new CameraProfile(label, number, login, secret);
            if (!next.save(activity)) { activity.toast("未能保存相机设置。"); return; }
            CameraService.State camera = CameraService.state();
            if (camera.active() && !next.sameConnection(existing)) {
                CameraService.stop(activity);
                activity.toast("相机配置已更新，请重新启动 FTP。");
            }
            dialog.dismiss();
            activity.render();
        });
    }

    private EditText field(LinearLayout panel, String label, int max, int type, String initial) {
        TextView title = activity.text(label, 13, MUTED, true);
        EditText input = activity.editText(label, max, type);
        input.setId(View.generateViewId());
        title.setLabelFor(input.getId());
        input.setText(initial);
        activity.add(panel, title, 7);
        activity.add(panel, input, 0);
        return input;
    }

    private void startCamera(AlbumStore.Album album) {
        cameraRequested = true;
        try {
            CameraService.start(activity, album.id());
            activity.requestNotifications();
        } catch (RuntimeException failure) {
            cameraRequested = false;
            activity.toast("无法启动相机 FTP 服务。");
        }
        activity.render();
    }

    private void showPhotos(LinearLayout screen, AlbumStore.Album album, int generation) {
        LinearLayout heading = activity.row();
        TextView label = activity.text("文件夹照片", 19, TEXT, true);
        heading.addView(label, activity.weighted(0));
        heading.addView(activity.button("刷新", false, v -> refresh()));
        activity.add(screen, heading, 14);
        if (folder == null || folder.error() != null || folder.photos().isEmpty()) {
            message(screen, folder == null ? "正在读取照片…" : folder.error() != null ? folder.error() : "文件夹里还没有照片。");
            return;
        }
        reviewGrid = new ReviewGrid(album, folder.photos(), generation);
        activity.add(screen, reviewGrid.view, 0);
        reviewGrid.appendThrough(photoLimit);
    }

    private record ReviewTile(Photo photo, View view, ImageView image) {}

    private final class ReviewGrid {
        private final LinearLayout view = activity.column();
        private final List<List<ReviewTile>> rows = new ArrayList<>();
        private final AlbumStore.Album album;
        private final List<Photo> photos;
        private final int generation;
        private final int columns;
        private final int tileHeight;
        private int rendered;
        private int loadedFrom;
        private int loadedTo;

        ReviewGrid(AlbumStore.Album album, List<Photo> photos, int generation) {
            this.album = album;
            this.photos = photos;
            this.generation = generation;
            int width = activity.getResources().getConfiguration().screenWidthDp;
            columns = width >= 640 ? 5 : 3;
            tileHeight = Math.min(148, (width - 60) / columns);
        }

        boolean hasMore() { return rendered < photos.size(); }

        void appendThrough(int count) {
            // Keep non-final batches aligned to whole rows, including on tablets.
            int limit = Math.min(((count + columns - 1) / columns) * columns, photos.size());
            while (rendered < limit) {
                LinearLayout row = activity.row();
                row.setGravity(Gravity.TOP);
                List<ReviewTile> tiles = new ArrayList<>(columns);
                for (int slot = 0; slot < columns; slot++) {
                    LinearLayout.LayoutParams position = activity.weighted(slot == 0 ? 0 : 6);
                    if (rendered < limit) {
                        ReviewTile tile = photoTile(album, photos.get(rendered++), tileHeight);
                        tiles.add(tile);
                        row.addView(tile.view(), position);
                    } else {
                        position.height = 1;
                        row.addView(new View(activity), position);
                    }
                }
                rows.add(tiles);
                activity.add(view, row, 8);
            }
            photoLimit = Math.max(photoLimit, rendered);
        }

        void loadThumbnails(int viewportTop, int viewportBottom) {
            int margin = activity.dp(180);
            int from = firstRowAfter(viewportTop - view.getTop() - margin);
            int to = firstRowAfter(viewportBottom - view.getTop() + margin) + 1;
            to = Math.min(rows.size(), to);
            for (int row = loadedFrom; row < loadedTo; row++) {
                if (row < from || row >= to) {
                    for (ReviewTile tile : rows.get(row)) resetThumbnail(tile.image());
                }
            }
            for (int row = from; row < to; row++) {
                if (row < loadedFrom || row >= loadedTo) {
                    for (ReviewTile tile : rows.get(row)) loadThumbnail(tile.photo(), generation, tile.image());
                }
            }
            loadedFrom = from;
            loadedTo = to;
        }

        private int firstRowAfter(int y) {
            int start = 0;
            int end = rows.size();
            while (start < end) {
                int middle = (start + end) / 2;
                if (view.getChildAt(middle).getBottom() <= y) start = middle + 1;
                else end = middle;
            }
            return start;
        }
    }

    private ReviewTile photoTile(AlbumStore.Album album, Photo photo, int height) {
        LinearLayout tile = activity.column();
        ImageView image = thumbnailImage();
        tile.addView(thumbnailFrame(image), new LinearLayout.LayoutParams(-1, activity.dp(height)));
        TextView caption = activity.text(photo.name(), 12, MUTED, false);
        caption.setSingleLine();
        caption.setEllipsize(TextUtils.TruncateAt.END);
        activity.add(tile, caption, 3);
        tile.setFocusable(true);
        tile.setContentDescription("预览 " + photo.name());
        tile.setOnClickListener(v -> preview(album, photo, true));
        return new ReviewTile(photo, tile, image);
    }

    private View thumbnail(Photo photo, int generation) {
        ImageView image = thumbnailImage();
        if (photo != null) loadThumbnail(photo, generation, image);
        return thumbnailFrame(image);
    }

    private FrameLayout thumbnailFrame(ImageView image) {
        FrameLayout cover = new FrameLayout(activity);
        cover.setBackground(activity.shape(SURFACE, LINE, 9));
        cover.setClipToOutline(true);
        cover.addView(image, new FrameLayout.LayoutParams(-1, -1));
        return cover;
    }

    private ImageView thumbnailImage() {
        ImageView image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        resetThumbnail(image);
        return image;
    }

    private void resetThumbnail(ImageView image) {
        image.setTag(null);
        image.setImageResource(R.drawable.ic_album);
        image.setAlpha(.35f);
    }

    private void loadThumbnail(Photo photo, int generation, ImageView image) {
        ThumbKey key = new ThumbKey(photo.key(), photo.date(), photo.size());
        image.setTag(key);
        Bitmap cached = thumbs.get(key);
        if (cached != null) showBitmap(image, cached);
        else images.execute(() -> {
            if (generation != renderGeneration) return;
            Bitmap bitmap = decode(photo, 380);
            if (bitmap == null) return;
            thumbs.put(key, bitmap);
            activity.runOnUiThread(() -> {
                if (generation == renderGeneration && key.equals(image.getTag()) && !activity.isDestroyed()) showBitmap(image, bitmap);
            });
        });
    }

    void updateShareScreen() {
        if (photoDialog != null) activity.applyShareScreen(photoDialog.getWindow());
    }

    private void preview(AlbumStore.Album album, Photo photo, boolean allowDelete) {
        FrameLayout canvas = new FrameLayout(activity);
        canvas.setBackgroundColor(BG);
        PhotoZoomView image = new PhotoZoomView(activity);
        image.setContentDescription(photo.name());
        canvas.addView(image, new FrameLayout.LayoutParams(-1, -1));
        TextView status = activity.text("正在打开照片…", 14, MUTED, false);
        canvas.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        LinearLayout holder = activity.column();
        int height = Math.max(180, (int) (activity.getResources().getConfiguration().screenHeightDp * .64));
        holder.addView(canvas, new LinearLayout.LayoutParams(-1, activity.dp(height)));
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(photo.name()).setView(holder)
                .setPositiveButton("关闭", null).setNegativeButton("100%", null);
        if (allowDelete) builder.setNeutralButton("删除照片", null);
        AlertDialog dialog = builder.create();
        photoDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            image.setOnImageEventListener(null);
            image.recycle();
            if (photoDialog == dialog) photoDialog = null;
        });
        dialog.show();
        updateShareScreen();
        if (allowDelete) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> confirmDelete(album, photo, dialog));
        }
        TextView zoom = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        zoom.setEnabled(false);
        zoom.setOnClickListener(v -> image.toggleActualSize());
        Runnable updateZoom = () -> {
            zoom.setText(image.isZoomed() ? "适应屏幕" : "100%");
            zoom.setEnabled(image.isReady() && (image.isZoomed() || image.getMinScale() < 1f));
        };
        image.setOnStateChangedListener(new SubsamplingScaleImageView.DefaultOnStateChangedListener() {
            @Override public void onScaleChanged(float scale, int origin) { updateZoom.run(); }
        });

        class Loader extends SubsamplingScaleImageView.DefaultOnImageEventListener {
            private boolean usingPreview;

            @Override public void onReady() {
                status.setVisibility(View.GONE);
                image.postOnAnimation(updateZoom);
            }

            @Override public void onImageLoadError(Exception failure) { fallback(); }

            @Override public void onTileLoadError(Exception failure) { fallback(); }

            void fallback() {
                if (!dialog.isShowing() || usingPreview) return;
                usingPreview = true;
                image.recycle();
                zoom.setEnabled(false);
                status.setVisibility(View.VISIBLE);
                work.execute(() -> {
                    Bitmap bitmap = decode(photo, 2048);
                    activity.runOnUiThread(() -> {
                        if (!dialog.isShowing() || activity.isDestroyed()) {
                            if (bitmap != null) bitmap.recycle();
                            return;
                        }
                        if (bitmap == null) status.setText("照片无法预览，可能已移动或格式不受支持。");
                        else {
                            image.setOrientation(SubsamplingScaleImageView.ORIENTATION_0);
                            image.setImage(ImageSource.bitmap(bitmap));
                        }
                    });
                });
            }
        }

        Loader loader = new Loader();
        image.setOnImageEventListener(loader);
        Uri file = AlbumMedia.photoDocument(album.folder(), photo);
        work.execute(() -> {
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
                if (!dialog.isShowing() || activity.isDestroyed()) return;
                if (originalRotation < 0) loader.fallback();
                else {
                    image.setOrientation(originalRotation);
                    image.setImage(ImageSource.uri(file));
                }
            });
        });
    }

    private void confirmDelete(AlbumStore.Album album, Photo photo, AlertDialog viewer) {
        if (!AlbumMedia.hasWriteGrant(activity.getContentResolver(), album.folder())) {
            activity.toast("文件夹为只读，请编辑相册并重新选择文件夹以授权。");
            return;
        }
        new AlertDialog.Builder(activity).setTitle("删除照片？")
                .setMessage("「" + photo.name() + "」将从相册文件夹中删除。")
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) -> {
                    viewer.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
                    work.execute(() -> {
                        boolean removed;
                        try { removed = AlbumMedia.delete(activity.getContentResolver(), album.folder(), photo); }
                        catch (IOException | RuntimeException error) { removed = false; }
                        if (removed) AlbumSignals.folderChanged(album.folder());
                        boolean success = removed;
                        activity.runOnUiThread(() -> {
                            if (activity.isDestroyed()) return;
                            if (success) viewer.dismiss();
                            else {
                                viewer.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                                activity.toast("删除失败，请检查文件夹权限或刷新列表。");
                            }
                        });
                    });
                }).show();
    }

    private void showDelivery(LinearLayout screen, AlbumStore.Album album, int generation) {
        if (folder == null || deliveryError || delivery.isEmpty()) {
            message(screen, folder == null ? "正在读取交付记录…" : deliveryError ? "无法读取交付记录。" : "还没有下载记录。访客下载原图或 ZIP 后，照片会出现在这里。");
            return;
        }
        DateFormat dates = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        Map<String, Photo> available = new HashMap<>();
        for (Photo photo : folder.photos()) available.put(photo.key(), photo);
        int count = Math.min(delivery.size(), deliveryLimit);
        for (int index = 0; index < count; index++) {
            DeliveryStore.Item item = delivery.get(index);
            Photo photo = available.get(item.photoKey());
            LinearLayout card = activity.card();
            LinearLayout line = activity.row();
            line.addView(thumbnail(photo, generation), new LinearLayout.LayoutParams(activity.dp(68), activity.dp(68)));
            LinearLayout info = activity.column();
            TextView filename = activity.text(item.name(), 16, TEXT, true);
            filename.setMaxLines(2);
            filename.setEllipsize(TextUtils.TruncateAt.END);
            activity.add(info, filename, 0);
            String details = "下载 " + item.downloads() + " 次  ·  " + dates.format(new Date(item.lastSent()));
            activity.add(info, activity.text(details, 13, MUTED, false), 4);
            line.addView(info, activity.weighted(12));
            if (photo == null) {
                activity.add(info, activity.text("原文件不可用", 12, MUTED, false), 4);
            } else {
                line.addView(activity.text("›", 21, MUTED, false));
                card.setFocusable(true);
                card.setContentDescription("预览 " + item.name() + "，" + details);
                card.setOnClickListener(v -> preview(album, photo, false));
            }
            card.addView(line);
            activity.add(screen, card, 9);
        }
        if (count < delivery.size()) activity.add(screen, activity.button("查看更多记录", false, v -> {
            deliveryLimit += DELIVERY_PAGE;
            activity.render();
        }), 12);
    }

    private Bitmap decode(Photo photo, int edge) {
        try {
            byte[] bytes = photo.preview().render(edge);
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }

    private void showBitmap(ImageView view, Bitmap bitmap) {
        view.setAlpha(1f);
        view.setImageBitmap(bitmap);
    }

    private void message(LinearLayout screen, String value) {
        LinearLayout card = activity.card();
        activity.add(card, activity.text(value, 14, MUTED, false), 0);
        activity.add(screen, card, 14);
    }
}
