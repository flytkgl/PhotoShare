package app.photoshare;

import static app.photoshare.MainActivity.*;

import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Album workspace: owns the album data, refresh pipeline and tab shell. The review grid,
 * preview dialog, delivery list and camera panel live in their own classes.
 */
final class AlbumWorkbench {
    static final int BADGE = 0xe00c0e11;
    static final int PHOTO_PAGE = 36;
    static final int DELIVERY_PAGE = 50;
    private static final PhotoRatings.Snapshot NO_RATINGS = new PhotoRatings.Snapshot(-1, Collections.emptyMap());
    private enum Tab { SHOOT, REVIEW, DELIVERED }

    record FolderState(String path, boolean writable, List<Photo> photos, int captures, String error) {}

    final MainActivity activity;
    final AlbumStore store;
    final ExecutorService work = Executors.newSingleThreadExecutor();
    final Thumbnails thumbnails;
    final PhotoFilters filters = new PhotoFilters();
    final Set<String> expandedDeliveries = new HashSet<>();

    private final Object refreshLock = new Object();
    private boolean refreshQueued, refreshRunning;
    private final CameraPanel cameraPanel;
    private final DeliveryPanel deliveryPanel;

    String id;
    Tab tab = Tab.SHOOT;
    FolderState folder;
    EditStore.AlbumEdits edits = EditStore.EMPTY;
    List<DeliveryStore.Group> delivery = Collections.emptyList();
    boolean deliveryError;
    int photoLimit = PHOTO_PAGE;
    PhotoRatings.Snapshot ratings = NO_RATINGS;
    int deliveryLimit = DELIVERY_PAGE;
    private volatile int loadGeneration;
    boolean listening;
    boolean cameraRequested;
    Dialog photoDialog;
    Runnable updatePreviewRating;
    Runnable updatePreviewEdit;
    ReviewGrid reviewGrid;
    private TextView renderStatus;

    private final Runnable cameraChanged = this::cameraUpdated;
    private final Consumer<AlbumSignals.Change> albumChanged = this::filesChanged;

    AlbumWorkbench(MainActivity activity, AlbumStore store, Bundle saved) {
        this.activity = activity;
        this.store = store;
        this.thumbnails = new Thumbnails(activity);
        this.cameraPanel = new CameraPanel(this);
        this.deliveryPanel = new DeliveryPanel(this);
        if (saved != null) {
            id = saved.getString("workspaceAlbum");
            tab = Tab.valueOf(saved.getString("workspaceTab", Tab.SHOOT.name()));
            photoLimit = saved.getInt("workspacePhotoLimit", PHOTO_PAGE);
            deliveryLimit = saved.getInt("deliveryLimit", DELIVERY_PAGE);
            List<String> expanded = saved.getStringArrayList("expandedDeliveries");
            if (expanded != null) expandedDeliveries.addAll(expanded);
            filters.rating = saved.getInt("workspaceRatingFilter", -1);
            filters.format = saved.getInt("workspaceFormatFilter", 0);
            filters.edit = saved.getInt("editFilter");
        }
    }

    String albumId() { return id; }

    void save(Bundle bundle) {
        bundle.putString("workspaceAlbum", id);
        bundle.putString("workspaceTab", tab.name());
        bundle.putInt("workspacePhotoLimit", photoLimit);
        bundle.putInt("deliveryLimit", deliveryLimit);
        bundle.putStringArrayList("expandedDeliveries", new ArrayList<>(expandedDeliveries));
        bundle.putInt("workspaceRatingFilter", filters.rating);
        bundle.putInt("workspaceFormatFilter", filters.format);
        bundle.putInt("editFilter", filters.edit);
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
        thumbnails.invalidate();
        work.shutdownNow();
        thumbnails.shutdown();
    }

    void setAlbum(String albumId) {
        id = albumId;
        tab = Tab.SHOOT;
        folder = null;
        delivery = Collections.emptyList();
        deliveryError = false;
        photoLimit = PHOTO_PAGE;
        filters.reset();
        edits = EditStore.EMPTY;
        ratings = NO_RATINGS;
        deliveryLimit = DELIVERY_PAGE;
        expandedDeliveries.clear();
        loadGeneration++;
        thumbnails.invalidate();
        if (listening) refresh();
    }

    private void filesChanged(AlbumSignals.Change change) {
        AlbumStore.Album album = store.find(id);
        if (album == null) return;
        if (id.equals(change.editingAlbum())) {
            String count = EditService.progress(id);
            if (count == null || renderStatus == null) refresh();
            else renderStatus.setText("正在生成成片  ·  " + count);
            return;
        }
        if (id.equals(change.ratedAlbum())) work.execute(() -> loadRatings(album.id()));
        if (id.equals(change.deliveredAlbum()) || AlbumMedia.folderIdentity(album.folder()).equals(change.folder())) refresh();
    }

    private void cameraUpdated() {
        cameraRequested = false;
        if (id != null) activity.render();
    }

    void refresh() {
        if (store.find(id) == null) return;
        // Coalesce bursts of change signals into one album scan; triggers that arrive while a
        // scan is running are merged into a single follow-up pass.
        synchronized (refreshLock) {
            refreshQueued = true;
            if (refreshRunning) return;
            refreshRunning = true;
        }
        work.execute(() -> {
            try {
                while (true) {
                    synchronized (refreshLock) {
                        if (!refreshQueued) {
                            refreshRunning = false;
                            return;
                        }
                        refreshQueued = false;
                    }
                    refreshOnce();
                }
            } catch (RuntimeException failure) {
                synchronized (refreshLock) { refreshRunning = false; }
                throw failure;
            }
        });
    }

    private void refreshOnce() {
        AlbumStore.Album album = store.find(id);
        if (album == null) return;
        int request = ++loadGeneration;
        FolderState details;
        EditStore.AlbumEdits loaded = EditStore.EMPTY;
        try {
            var resolver = activity.getContentResolver();
            List<Photo> files = AlbumMedia.scan(resolver, album.folder());
            loaded = EditStore.get(activity).snapshot(resolver, album, files);
            details = new FolderState(AlbumMedia.folderAccessPath(activity, album.folder()),
                    AlbumMedia.hasWriteGrant(resolver, album.folder()), files, Photo.captureCount(files), null);
        } catch (IOException | RuntimeException inaccessible) {
            details = new FolderState(null, false, Collections.emptyList(), 0, "无法读取文件夹，请重新选择或授权。");
        }
        List<DeliveryStore.Group> history;
        boolean failed;
        try {
            history = DeliveryStore.get(activity).list(album.id(), details.photos(), loaded.images());
            failed = false;
        } catch (RuntimeException unavailable) {
            history = Collections.emptyList();
            failed = true;
        }
        FolderState newFolder = details;
        EditStore.AlbumEdits retouched = loaded;
        List<DeliveryStore.Group> newHistory = history;
        boolean error = failed;
        PhotoRatings.Snapshot newRatings = readRatings(album.id());
        activity.runOnUiThread(() -> {
            if (!listening || request != loadGeneration || activity.isDestroyed()) return;
            folder = newFolder;
            boolean editChanged = !edits.edits().equals(retouched.edits());
            edits = retouched;
            if (editChanged && updatePreviewEdit != null) updatePreviewEdit.run();
            delivery = newHistory;
            deliveryError = error;
            if (newRatings != null && newRatings.revision() >= ratings.revision()) ratings = newRatings;
            if (updatePreviewRating != null) updatePreviewRating.run();
            activity.render();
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
            if (reviewGrid == null || (filters.rating >= 0 && !filteredPhotos().equals(reviewGrid.photos))) {
                activity.render();
            } else {
                reviewGrid.updateRatings();
            }
        });
    }

    void setRating(AlbumStore.Album album, Photo photo, int stars) {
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

    void chooseRating(AlbumStore.Album album, Photo photo) {
        String[] choices = {"清除星级", "★  1 星", "★★  2 星", "★★★  3 星", "★★★★  4 星", "★★★★★  5 星"};
        new AlertDialog.Builder(activity).setTitle(photo.name())
                .setSingleChoiceItems(choices, ratings.stars(photo), (dialog, which) -> {
                    dialog.dismiss();
                    setRating(album, photo, which);
                }).setNegativeButton("取消", null).show();
    }

    String editLabel(Photo source) {
        EditStore.Edit edit = edits.edit(source);
        if (edit == null || (!edit.pending() && !edit.failed() && edit.output() == null)) return "";
        if (!edit.pending() && !edit.failed() && edits.image(source) == null) return "成片缺失";
        return edit.badge();
    }

    void showEditProgress(LinearLayout screen, AlbumStore.Album album) {
        renderStatus = null;
        int errors = 0, waiting = 0;
        String reason = "";
        for (EditStore.Edit e : edits.edits().values()) {
            if (e.pending()) waiting++;
            if (e.failed()) { errors++; reason = e.error(); }
        }
        if (errors + waiting == 0) return;
        LinearLayout line = activity.row();
        String run = EditService.progress(album.id());
        String caption = waiting > 0 ? "生成成片中 · " + (run == null ? waiting + " 张待处理" : run) :
                errors + " 张生成失败 · " + reason;
        renderStatus = activity.text(caption, 13, waiting > 0 ? MUTED : ERROR, false);
        renderStatus.setMaxLines(2);
        line.addView(renderStatus, activity.weighted(0));
        if (run == null) {
            boolean retry = waiting == 0;
            line.addView(activity.compactButton(retry ? "重试失败项" : "继续生成", false, v -> {
                v.setEnabled(false);
                work.execute(() -> {
                    if (retry) EditStore.get(activity).retry(album);
                    activity.runOnUiThread(() -> {
                        if (activity.isDestroyed()) return;
                        try { EditService.start(activity); }
                        catch (RuntimeException error) { activity.toast("任务已暂停，请重新打开相册"); }
                        refresh();
                    });
                });
            }));
        }
        activity.add(screen, line, 4);
    }

    void changePublication(AlbumStore.Album album, Photo source, Dialog viewer) {
        EditStore.Edit edit = edits.edit(source);
        if (edit == null || edit.pending() || edit.output() == null) return;
        boolean publish = !edit.visible();
        String action = publish ? "重新发布" : "撤回";
        new AlertDialog.Builder(activity).setTitle(action + "成片？")
                .setMessage(publish ? "网页将重新显示手机里保存的这张成片。"
                        : "网页将下架这张成片。原片继续分享，手机保留成片和调整参数。")
                .setNegativeButton("取消", null).setPositiveButton(action, (dialog, k) -> {
                    viewer.dismiss();
                    work.execute(() -> {
                        boolean changed;
                        try {
                            changed = EditStore.get(activity).setPublished(album, source, edit, publish);
                        } catch (RuntimeException failure) {
                            activity.runOnUiThread(() -> activity.toast("无法更新发布状态，请重试"));
                            return;
                        }
                        if (changed) AlbumSignals.folderChanged(album.folder());
                        activity.runOnUiThread(() -> activity.toast(changed ? "已" + action + "成片" : "照片状态已更新，请重试"));
                    });
                }).show();
    }

    boolean render(LinearLayout screen) {
        reviewGrid = null;
        AlbumStore.Album album = store.find(id);
        if (album == null) return false;
        thumbnails.invalidate();
        int generation = thumbnails.generation();
        CameraService.State camera = CameraService.state();
        ShareService.State share = ShareService.state(album.id());

        LinearLayout toolbar = activity.row();
        toolbar.addView(backButton("返回相册", v -> activity.openAlbum(null)));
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
        TextView more = activity.toolButton("⋯", "相册选项", v -> activity.showAlbumMenu(v,
                () -> activity.editAlbum(album), tab == Tab.REVIEW ? "刷新照片" : null, this::refresh));
        more.setTextSize(21);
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
        activity.add(screen, tabs, 4);
        View divider = new View(activity);
        divider.setBackgroundColor(LINE);
        screen.addView(divider, new LinearLayout.LayoutParams(-1, activity.dp(1)));
        switch (tab) {
            case SHOOT -> cameraPanel.show(screen, album, camera);
            case REVIEW -> showPhotos(screen, album, generation);
            case DELIVERED -> deliveryPanel.show(screen, album, generation);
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

    View backButton(String description, View.OnClickListener action) {
        Glyph back = new Glyph(activity, 18, TEXT);
        back.setPadding(activity.dp(11), 0, activity.dp(11), 0);
        back.setContentDescription(description);
        back.setFocusable(true);
        back.setBackgroundResource(android.R.drawable.list_selector_background);
        back.setOnClickListener(action);
        back.setLayoutParams(new LinearLayout.LayoutParams(activity.dp(44), activity.dp(44)));
        return back;
    }

    private void addTab(LinearLayout group, Tab value, String label, String count) {
        boolean selected = value == tab;
        String title = count == null ? label : label + " " + count;
        TextView button = activity.toolButton(title, title, v -> {
            tab = value;
            activity.renderFromTop();
        });
        button.setTextSize(15);
        button.setTextColor(selected ? ACCENT : MUTED);
        button.setSelected(selected);
        GradientDrawable indicator = activity.shape(selected ? ACCENT : Color.TRANSPARENT, 0, 3);
        indicator.setSize(activity.dp(19), activity.dp(4));
        button.setCompoundDrawablesWithIntrinsicBounds(null, null, null, indicator);
        button.setPadding(0, activity.dp(6), 0, activity.dp(2));
        button.setMinHeight(activity.dp(48));
        group.addView(button, activity.weighted(0));
    }

    private void showPhotos(LinearLayout screen, AlbumStore.Album album, int generation) {
        if (folder == null || folder.error() != null || folder.photos().isEmpty()) {
            message(screen, folder == null ? "正在读取照片…" : folder.error() != null ? folder.error() : "文件夹里还没有照片。");
            return;
        }
        showEditProgress(screen, album);
        LinearLayout filtersRow = activity.row();
        filtersRow.addView(filterButton("按星级筛选", PhotoFilters.RATING, filters.rating + 1, which -> filters.rating = which - 1));
        filtersRow.addView(filterButton("按格式筛选", PhotoFilters.FORMAT, filters.format, which -> filters.format = which));
        filtersRow.addView(filterButton("按修图状态筛选", PhotoFilters.EDIT, filters.edit, which -> filters.edit = which));
        List<Photo> filtered = filteredPhotos();
        LinearLayout tools = activity.row();
        HorizontalScrollView scroller = new HorizontalScrollView(activity);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.addView(filtersRow);
        tools.addView(scroller, activity.weighted(0));
        if (filters.active()) {
            tools.addView(activity.text(filtered.size() + " 张", 12, MUTED, false));
        }
        activity.add(screen, tools, 4);
        if (filtered.isEmpty()) {
            message(screen, "没有符合筛选条件的照片。");
            return;
        }
        reviewGrid = new ReviewGrid(this, album, filtered, generation);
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
        boolean active = current != 0;
        button.setTextColor(active ? ACCENT : TEXT);
        button.setTextSize(13);
        button.setSelected(active);
        button.setBackground(new InsetDrawable(activity.buttonBackground(active ? Editor.FADED : SURFACE,
                active ? 0xff437762 : Color.TRANSPARENT, 17), 0, activity.dp(5), activity.dp(5), activity.dp(5)));
        button.setPadding(activity.dp(10), 0, activity.dp(15), 0);
        button.setContentDescription(title + "，当前" + choices[current]);
        return button;
    }

    private List<Photo> filteredPhotos() {
        return filters.apply(folder.photos(), folder.captures(), ratings, edits);
    }

    void updateShareScreen() {
        if (photoDialog != null) activity.applyShareScreen(photoDialog.getWindow());
    }

    void message(LinearLayout screen, String value) {
        LinearLayout card = activity.card();
        activity.add(card, activity.text(value, 14, MUTED, false), 0);
        activity.add(screen, card, 14);
    }
}
