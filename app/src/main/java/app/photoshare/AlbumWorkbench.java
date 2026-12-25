package app.photoshare;

import static app.photoshare.MainActivity.*;

import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.InsetDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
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
import java.util.function.IntConsumer;

final class AlbumWorkbench {
    private enum Tab { SHOOT, REVIEW, DELIVERED }
    private record FolderState(String path, boolean writable, List<Photo> photos, int captures, String error) {}
    private record ThumbKey(String photo, long date, long bytes) {}
    private static final int PHOTO_PAGE = 36;
    private static final int DELIVERY_PAGE = 50;
    private static final String[] RATING_FILTERS = {"全部星级", "未评级", "1 星", "2 星", "3 星", "4 星", "5 星"};
    private static final String[] FORMAT_FILTERS = {"全部格式", "RAW", "JPG"};
    private static final PhotoRatings.Snapshot NO_RATINGS = new PhotoRatings.Snapshot(-1, Collections.emptyMap());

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
    private int ratingFilter = -1;
    private int formatFilter;
    private PhotoRatings.Snapshot ratings = NO_RATINGS;
    private int deliveryLimit = DELIVERY_PAGE;
    private int loadGeneration;
    private volatile int renderGeneration;
    private boolean listening;
    private boolean cameraRequested;
    private Dialog photoDialog;
    private Runnable updatePreviewRating;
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
            ratingFilter = saved.getInt("workspaceRatingFilter", -1);
            formatFilter = saved.getInt("workspaceFormatFilter", 0);
        }
    }

    String albumId() { return id; }

    void save(Bundle bundle) {
        bundle.putString("workspaceAlbum", id);
        bundle.putString("workspaceTab", tab.name());
        bundle.putInt("workspacePhotoLimit", photoLimit);
        bundle.putInt("workspaceRatingFilter", ratingFilter);
        bundle.putInt("workspaceFormatFilter", formatFilter);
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
        ratingFilter = -1;
        formatFilter = 0;
        ratings = NO_RATINGS;
        deliveryLimit = DELIVERY_PAGE;
        loadGeneration++;
        renderGeneration++;
        if (listening) refresh();
    }

    private void filesChanged(AlbumSignals.Change change) {
        AlbumStore.Album album = store.find(id);
        if (album == null) return;
        if (id.equals(change.ratedAlbum())) work.execute(() -> loadRatings(album.id()));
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
                List<Photo> files = AlbumMedia.scan(resolver, album.folder());
                details = new FolderState(AlbumMedia.folderAccessPath(activity, album.folder()),
                        AlbumMedia.hasWriteGrant(resolver, album.folder()), files, Photo.captureCount(files), null);
            } catch (IOException | RuntimeException inaccessible) {
                details = new FolderState(null, false, Collections.emptyList(), 0, "无法读取文件夹，请重新选择或授权。");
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
            PhotoRatings.Snapshot newRatings = readRatings(album.id());
            activity.runOnUiThread(() -> {
                if (!listening || request != loadGeneration || activity.isDestroyed()) return;
                folder = newFolder;
                delivery = newHistory;
                deliveryError = error;
                if (newRatings != null && newRatings.revision() >= ratings.revision()) ratings = newRatings;
                if (updatePreviewRating != null) updatePreviewRating.run();
                activity.render();
            });
        });
    }

    private PhotoRatings.Snapshot readRatings(String album) {
        try { return RatingStore.get(activity).forAlbum(album).snapshot(); }
        catch (RuntimeException unavailable) { return null; }
    }

    private void loadRatings(String album) {
        PhotoRatings.Snapshot updated = readRatings(album);
        if (updated == null) return;
        activity.runOnUiThread(() -> {
            if (!listening || activity.isDestroyed() || !album.equals(id)
                    || updated.revision() <= ratings.revision()) return;
            ratings = updated;
            if (updatePreviewRating != null) updatePreviewRating.run();
            if (tab != Tab.REVIEW || folder == null || folder.photos().isEmpty()) return;
            if (reviewGrid == null || (ratingFilter >= 0 && !filteredPhotos().equals(reviewGrid.photos))) {
                activity.render();
            } else {
                reviewGrid.updateRatings();
            }
        });
    }

    private void setRating(AlbumStore.Album album, Photo photo, int stars) {
        work.execute(() -> {
            try {
                RatingStore.get(activity).forAlbum(album.id()).set(photo, stars);
            } catch (RuntimeException unavailable) {
                activity.runOnUiThread(() -> {
                    if (!activity.isDestroyed()) activity.toast("暂时无法保存星级，请重试。");
                });
            }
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
        TextView back = activity.compactButton("‹", false, v -> activity.openAlbum(null));
        back.setTextSize(23);
        back.setContentDescription("返回相册");
        toolbar.addView(back, new LinearLayout.LayoutParams(activity.dp(44), -2));
        int width = activity.getResources().getConfiguration().screenWidthDp;
        TextView name = activity.text(album.name(), width < 360 ? 19 : 21, TEXT, true);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        if (Build.VERSION.SDK_INT >= 28) name.setAccessibilityHeading(true);
        toolbar.addView(name, activity.weighted(7));
        TextView shareButton = activity.compactButton(share.active() ? "分享中" : "分享", true,
                v -> activity.sharing(album));
        LinearLayout.LayoutParams spaced = new LinearLayout.LayoutParams(-2, -2);
        spaced.leftMargin = activity.dp(5);
        toolbar.addView(shareButton, spaced);
        TextView more = activity.compactButton("⋯", false, v -> activity.showAlbumMenu(v,
                () -> activity.editAlbum(album), tab == Tab.REVIEW ? "刷新照片" : null, this::refresh));
        more.setTextSize(21);
        more.setContentDescription("相册选项");
        LinearLayout.LayoutParams morePosition = new LinearLayout.LayoutParams(activity.dp(44), -2);
        morePosition.leftMargin = activity.dp(4);
        toolbar.addView(more, morePosition);
        activity.add(screen, toolbar, 0);

        if (share.error() != null) {
            activity.add(screen, activity.text(share.error(), 13, ERROR, false), 5);
        }

        LinearLayout tabs = activity.row();
        addTab(tabs, Tab.SHOOT, "拍摄", album.id().equals(camera.album()) && camera.active()
                ? Integer.toString(camera.received()) : null);
        addTab(tabs, Tab.REVIEW, "选片", folder == null ? null : Integer.toString(folder.captures()));
        addTab(tabs, Tab.DELIVERED, "已交付", folder == null ? null : Integer.toString(delivery.size()));
        activity.add(screen, tabs, 7);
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
        TextView button = activity.compactButton(title, value == tab, v -> {
            tab = value;
            activity.renderFromTop();
        });
        button.setPadding(activity.dp(5), 0, activity.dp(5), 0);
        button.setSelected(value == tab);
        group.addView(button, activity.weighted(group.getChildCount() == 0 ? 0 : 4));
    }

    private void showCamera(LinearLayout screen, AlbumStore.Album album, CameraService.State camera) {
        CameraProfile profile = CameraProfile.load(activity);
        boolean own = album.id().equals(camera.album());
        boolean active = own && camera.active();
        boolean pending = album.id().equals(camera.pendingAlbum());
        LinearLayout panel = activity.card();
        activity.add(panel, activity.text("相机 FTP", 21, TEXT, true), 0);
        if (folder != null && folder.error() == null) addSetting(panel, "收图文件夹", folder.path());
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
        if (folder == null || folder.error() != null || folder.photos().isEmpty()) {
            message(screen, folder == null ? "正在读取照片…" : folder.error() != null ? folder.error() : "文件夹里还没有照片。");
            return;
        }
        LinearLayout filters = activity.row();
        filters.addView(filterButton("按星级筛选", RATING_FILTERS, ratingFilter + 1, which -> ratingFilter = which - 1));
        TextView format = filterButton("按格式筛选", FORMAT_FILTERS, formatFilter, which -> formatFilter = which);
        LinearLayout.LayoutParams formatSize = new LinearLayout.LayoutParams(-2, -2);
        formatSize.setMarginStart(activity.dp(5));
        filters.addView(format, formatSize);
        List<Photo> filtered = filteredPhotos();
        if (ratingFilter >= 0 || formatFilter != 0) {
            TextView count = activity.text(filtered.size() + " 张照片", 13, MUTED, false);
            filters.addView(count, activity.weighted(10));
        }
        activity.add(screen, filters, 4);
        if (filtered.isEmpty()) {
            message(screen, "没有符合筛选条件的照片。");
            return;
        }
        reviewGrid = new ReviewGrid(album, filtered, generation);
        activity.add(screen, reviewGrid.view, 3);
        reviewGrid.appendThrough(photoLimit);
    }

    private TextView filterButton(String title, String[] choices, int current, IntConsumer select) {
        TextView button = activity.compactButton(choices[current] + "  ▾", false, v ->
                new AlertDialog.Builder(activity).setTitle(title)
                        .setSingleChoiceItems(choices, current, (dialog, which) -> {
                            dialog.dismiss();
                            if (current == which) return;
                            select.accept(which);
                            photoLimit = PHOTO_PAGE;
                            activity.renderFromTop();
                        }).setNegativeButton("关闭", null).show());
        button.setContentDescription(title + "，当前" + choices[current]);
        return button;
    }

    private List<Photo> filteredPhotos() {
        if (ratingFilter < 0 && formatFilter == 0 && folder.captures() == folder.photos().size()) return folder.photos();
        List<Photo> matches = new ArrayList<>();
        for (Photo photo : folder.photos()) {
            if (formatFilter == 0 && photo.pairedRaw()) continue;
            if (formatFilter == 1 && photo.format() != PhotoNames.Format.RAW) continue;
            if (formatFilter == 2 && photo.format() != PhotoNames.Format.JPG) continue;
            if (ratingFilter < 0 || ratings.stars(photo) == ratingFilter) matches.add(photo);
        }
        return matches;
    }

    private record ReviewTile(Photo photo, View view, ImageView image, TextView rating) {}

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
            tileHeight = Math.min(148, (width - 2 * activity.screenGutterDp() - (columns - 1) * 4) / columns);
        }

        boolean hasMore() { return rendered < photos.size(); }

        void updateRatings() {
            for (List<ReviewTile> row : rows) {
                for (ReviewTile tile : row) updateRatingBadge(tile.rating(), tile.photo());
            }
        }

        void appendThrough(int count) {
            // Keep non-final batches aligned to whole rows, including on tablets.
            int limit = Math.min(((count + columns - 1) / columns) * columns, photos.size());
            while (rendered < limit) {
                LinearLayout row = activity.row();
                row.setGravity(Gravity.TOP);
                List<ReviewTile> tiles = new ArrayList<>(columns);
                for (int slot = 0; slot < columns; slot++) {
                    LinearLayout.LayoutParams position = activity.weighted(slot == 0 ? 0 : 4);
                    if (rendered < limit) {
                        ReviewTile tile = photoTile(album, photos, rendered++, tileHeight);
                        tiles.add(tile);
                        row.addView(tile.view(), position);
                    } else {
                        position.height = 1;
                        row.addView(new View(activity), position);
                    }
                }
                rows.add(tiles);
                activity.add(view, row, rows.size() == 1 ? 0 : 4);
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

    private ReviewTile photoTile(AlbumStore.Album album, List<Photo> photos, int index, int height) {
        Photo photo = photos.get(index);
        LinearLayout tile = activity.column();
        ImageView image = thumbnailImage();
        FrameLayout cover = thumbnailFrame(image);
        if (photo.partner() != null || photo.format() == PhotoNames.Format.RAW) {
            String label = formatFilter == 0 && photo.partner() != null ? "RAW+JPG" : photo.format().name();
            TextView format = activity.text(label, 10, TEXT, true);
            format.setBackground(activity.shape(0xdd151917, 0x55ffffff, 5));
            format.setPadding(activity.dp(5), activity.dp(2), activity.dp(5), activity.dp(2));
            FrameLayout.LayoutParams tag = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            tag.setMargins(activity.dp(4), activity.dp(4), 0, 0);
            cover.addView(format, tag);
        }
        TextView rating = activity.compactButton("", false, v -> chooseRating(album, photo));
        rating.setTextSize(12);
        rating.setBackground(new InsetDrawable(rating.getBackground(), activity.dp(4), activity.dp(8),
                activity.dp(4), activity.dp(8)));
        rating.setPadding(0, 0, 0, 0);
        FrameLayout.LayoutParams badge = new FrameLayout.LayoutParams(activity.dp(44), activity.dp(44),
                Gravity.BOTTOM | Gravity.END);
        cover.addView(rating, badge);
        updateRatingBadge(rating, photo);
        tile.addView(cover, new LinearLayout.LayoutParams(-1, activity.dp(height)));
        TextView caption = activity.text(photo.name(), 11, MUTED, false);
        caption.setSingleLine();
        caption.setEllipsize(TextUtils.TruncateAt.END);
        activity.add(tile, caption, 2);
        tile.setFocusable(true);
        tile.setContentDescription("预览 " + photo.name());
        tile.setOnClickListener(v -> new Preview(album, photos, index, true).show());
        return new ReviewTile(photo, tile, image, rating);
    }

    private void updateRatingBadge(TextView badge, Photo photo) {
        int stars = ratings.stars(photo);
        badge.setText(stars == 0 ? "☆" : "★ " + stars);
        badge.setTextColor(stars == 0 ? TEXT : ACCENT);
        badge.setContentDescription("评分 " + photo.name() + "，" + RATING_FILTERS[stars + 1]);
    }

    private void chooseRating(AlbumStore.Album album, Photo photo) {
        String[] choices = {"清除星级", "★  1 星", "★★  2 星", "★★★  3 星", "★★★★  4 星", "★★★★★  5 星"};
        new AlertDialog.Builder(activity).setTitle(photo.name())
                .setSingleChoiceItems(choices, ratings.stars(photo), (dialog, which) -> {
                    dialog.dismiss();
                    setRating(album, photo, which);
                }).setNegativeButton("取消", null).show();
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

    private void loadThumbnail(Photo file, int generation, ImageView image) {
        Photo photo = file.previewSource();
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

    private final class Preview {
        private final Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        private final FrameLayout canvas = new FrameLayout(activity);
        private final LinearLayout toolbar = activity.row();
        private final LinearLayout footer = activity.column();
        private final TextView title = activity.text("", 16, TEXT, true);
        private final TextView position = activity.text("", 12, MUTED, false);
        private final TextView status = activity.text("", 14, MUTED, false);
        private final TextView zoom;
        private final AlbumStore.Album album;
        private final List<Photo> photos;
        private final TextView delete;
        private final boolean merged;
        private WindowInsetsControllerCompat systemBars;
        private PhotoZoomView image;
        private int index;

        Preview(AlbumStore.Album album, List<Photo> photos, int index, boolean allowDelete) {
            this.album = album;
            this.photos = photos;
            this.index = index;
            merged = allowDelete && formatFilter == 0;
            zoom = activity.compactButton("100%", false, v -> image.toggleActualSize());
            delete = allowDelete ? activity.compactButton("删除照片", false,
                    this::chooseFileToDelete) : null;
        }

        private void chooseFileToDelete(View button) {
            Photo photo = currentPhoto();
            if (!merged || photo.partner() == null) {
                confirmDelete(album, photo, dialog, button);
                return;
            }
            String[] names = {photo.name(), photo.partner().name()};
            new AlertDialog.Builder(activity).setTitle("选择要删除的文件")
                    .setItems(names, (choice, index) -> confirmDelete(album,
                            index == 0 ? photo : photo.partner(), dialog, button))
                    .setNegativeButton("取消", null).show();
        }

        void show() {
            FrameLayout layout = new FrameLayout(activity);
            layout.setBackgroundColor(BG);
            canvas.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            layout.addView(canvas, new FrameLayout.LayoutParams(-1, -1));

            title.setSingleLine();
            title.setEllipsize(TextUtils.TruncateAt.END);
            toolbar.addView(title, activity.weighted(0));
            if (photos.size() > 1) toolbar.addView(position);
            TextView close = activity.compactButton("关闭", false, v -> dialog.dismiss());
            LinearLayout.LayoutParams end = new LinearLayout.LayoutParams(-2, -2);
            end.setMarginStart(activity.dp(8));
            toolbar.addView(close, end);

            if (delete != null) addRatingControls();
            LinearLayout actions = activity.row();
            actions.addView(zoom, activity.weighted(0));
            if (delete != null) actions.addView(delete, activity.weighted(4));
            activity.add(footer, actions, 4);
            toolbar.setBackgroundColor(0xe6101311);
            footer.setBackgroundColor(0xe6101311);
            layout.addView(toolbar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
            layout.addView(footer, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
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
                if (photoDialog == dialog) {
                    photoDialog = null;
                    updatePreviewRating = null;
                }
            });
            photoDialog = dialog;
            dialog.show();
            systemBars = configurePreviewWindow(dialog.getWindow());
            setControlsVisible(true);
            ViewCompat.requestApplyInsets(layout);
            updateShareScreen();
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
            String filename = merged && photo.partner() != null ? "RAW+JPG · " + photo.name() : photo.name();
            title.setText(photo.pairedRaw() ? filename + " · JPG 预览" : filename);
            position.setText((index + 1) + " / " + photos.size());
            status.setText("正在打开照片…");
            status.setVisibility(View.VISIBLE);
            zoom.setText("100%");
            zoom.setEnabled(false);
            if (delete != null) updatePreviewRating.run();

            PhotoZoomView page = new PhotoZoomView(activity, this::turnPage);
            page.setOnClickListener(v -> {
                setControlsVisible(toolbar.getVisibility() != View.VISIBLE);
                describePhoto(page, photo);
            });
            describePhoto(page, photo);
            image = page;
            canvas.addView(page, 0, new FrameLayout.LayoutParams(-1, -1));
            loadImage(photo.previewSource(), page);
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
                    work.execute(() -> {
                        Bitmap bitmap = decode(photo, 2048);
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
                TextView star = activity.compactButton("☆", false, v -> setRating(album, currentPhoto(), score));
                star.setPadding(0, 0, 0, 0);
                star.setContentDescription("评为 " + score + " 星");
                stars.add(star);
                row.addView(star, activity.weighted(value == 1 ? 0 : 4));
            }
            TextView clear = activity.compactButton("×", false, v -> setRating(album, currentPhoto(), 0));
            clear.setPadding(0, 0, 0, 0);
            clear.setContentDescription("清除星级");
            row.addView(clear, activity.weighted(4));
            activity.add(footer, row, 0);
            updatePreviewRating = () -> {
                int score = ratings.stars(currentPhoto());
                for (int index = 0; index < stars.size(); index++) {
                    TextView star = stars.get(index);
                    star.setText(index < score ? "★" : "☆");
                    star.setTextColor(index < score ? ACCENT : TEXT);
                    star.setSelected(index + 1 == score);
                }
                clear.setEnabled(score != 0);
            };
        }
    }

    private WindowInsetsControllerCompat configurePreviewWindow(Window window) {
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

    private void confirmDelete(AlbumStore.Album album, Photo photo, Dialog viewer, View button) {
        if (!AlbumMedia.hasWriteGrant(activity.getContentResolver(), album.folder())) {
            activity.toast("文件夹为只读，请编辑相册并重新选择文件夹以授权。");
            return;
        }
        new AlertDialog.Builder(activity).setTitle("删除照片？")
                .setMessage("「" + photo.name() + "」将从相册文件夹中删除。")
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) -> {
                    button.setEnabled(false);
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
                                button.setEnabled(true);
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
        List<Photo> previewPhotos = new ArrayList<>();
        for (int index = 0; index < delivery.size(); index++) {
            DeliveryStore.Item item = delivery.get(index);
            Photo photo = available.get(item.photoKey());
            int previewIndex = previewPhotos.size();
            if (photo != null) previewPhotos.add(photo);
            if (index >= count) continue;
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
                card.setOnClickListener(v -> new Preview(album, previewPhotos, previewIndex, false).show());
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
