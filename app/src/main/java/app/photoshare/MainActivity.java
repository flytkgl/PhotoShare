package app.photoshare;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListPopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.graphics.ColorUtils;

import java.util.function.IntConsumer;

/** Home screen: album list and shared styling helpers used by the workspace panels. */
public final class MainActivity extends Activity {
    private static final int NOTIFICATION_REQUEST = 2;
    static final int POWER_HELP_ID = View.generateViewId();
    static final int BG = Editor.BG;
    static final int SURFACE = Editor.PAPER;
    static final int LINE = Editor.LINE;
    static final int TEXT = Editor.TEXT;
    static final int MUTED = Editor.SOFT;
    static final int ACCENT = Editor.ACCENT;
    private static final int INK = 0xff0c1815;
    static final int ERROR = 0xffffad9f;

    private AlbumStore store;
    private LinearLayout content;
    private ScrollView scroll;
    private AlbumForm albumForm;
    private SharePanel sharePanel;
    private AlbumWorkbench workbench;
    private UpdateDialog updates;

    private final Runnable reviewViewportChanged = () -> {
        if (content.isLayoutRequested()) return;
        int height = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
        if (height <= 0) return;
        int top = scroll.getScrollY() + scroll.getPaddingTop() - content.getTop();
        workbench.onViewportChanged(top, height, content.getHeight());
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new AlbumStore(this);
        CameraProfile.load(this);
        workbench = new AlbumWorkbench(this, store, saved);
        albumForm = new AlbumForm(this, store);
        sharePanel = new SharePanel(this, store);
        updates = new UpdateDialog(this);
        if (saved != null) {
            albumForm.restore(saved);
            sharePanel.restore(saved);
        } else if (getIntent().hasExtra("openAlbum")) {
            workbench.setAlbum(getIntent().getStringExtra("openAlbum"));
        }
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        content = column();
        int inset = screenGutterDp();
        content.setPadding(dp(inset), dp(8), dp(inset), dp(18));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> scheduleReviewViewport());
        content.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom)
                -> scheduleReviewViewport());
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return insets;
        });
        setContentView(scroll);
    }

    @Override protected void onStart() {
        super.onStart();
        sharePanel.start();
        workbench.start();
        // Resume a confirmed batch after Android stopped the process or timed out a data-sync service.
        new Thread(() -> {
            if (EditStore.get(this).pending(null)) runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) try { EditService.start(this); }
                catch (RuntimeException unavailable) { toast("生成任务暂停，请重新打开相册"); }
            });
        }, "edit-recovery").start();
        render();
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        updates.resume();
        sharePanel.resume();
        updateShareScreen();
    }

    @Override protected void onPause() {
        updates.pause();
        sharePanel.pause();
        super.onPause();
    }

    @Override protected void onStop() {
        sharePanel.stop();
        workbench.stop();
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        albumForm.save(out);
        sharePanel.save(out);
        workbench.save(out);
    }

    @Override protected void onDestroy() {
        scroll.removeCallbacks(reviewViewportChanged);
        sharePanel.destroy();
        workbench.destroy();
        updates.destroy();
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.hasExtra("openAlbum")) openAlbum(intent.getStringExtra("openAlbum"));
    }

    @Override public void onBackPressed() {
        if (workbench.albumId() != null) openAlbum(null);
        else super.onBackPressed();
    }

    void openAlbum(String id) {
        workbench.setAlbum(id);
        scroll.scrollTo(0, 0);
        render();
    }

    void renderFromTop() {
        scroll.scrollTo(0, 0);
        render();
    }

    void render() {
        int priorScroll = scroll.getScrollY();
        content.removeAllViews();
        if (workbench.render(content)) {
            scroll.post(() -> {
                scroll.scrollTo(0, priorScroll);
                scheduleReviewViewport();
            });
            return;
        }

        LinearLayout brand = row();
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_album);
        brand.addView(mark, new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView title = text("近享相册", 22, TEXT, true);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        brand.addView(title, weighted(8));
        brand.addView(compactButton("＋ 新建相册", true, v -> albumForm.create()));
        TextView menu = toolButton("⋯", "首页菜单", v -> showMenu(v, new String[]{"检查更新"}, ignored -> updates.show()));
        menu.setTextSize(21);
        LinearLayout.LayoutParams menuSize = new LinearLayout.LayoutParams(dp(44), -2);
        menuSize.setMarginStart(dp(4));
        brand.addView(menu, menuSize);
        content.addView(brand);

        var albums = store.all();
        if (albums.isEmpty()) {
            LinearLayout empty = card();
            add(empty, text("还没有相册", 19, TEXT, true), 0);
            add(empty, text("选择一个照片文件夹。相册会读取其中的照片，并保留原文件。", 14, MUTED, false), 9);
            add(content, empty, 12);
        }
        for (AlbumStore.Album album : albums) add(content, albumCard(album), 10);
        scroll.post(() -> scroll.scrollTo(0, priorScroll));
    }

    private void scheduleReviewViewport() {
        scroll.removeCallbacks(reviewViewportChanged);
        scroll.post(reviewViewportChanged);
    }

    void updateShareScreen() {
        applyShareScreen(getWindow());
        sharePanel.updateShareScreen();
        workbench.updateShareScreen();
    }

    void applyShareScreen(Window window) {
        if (window == null) return;
        int flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        boolean enabled = ShareService.keepScreenOn();
        if (enabled == ((window.getAttributes().flags & flag) != 0)) return;
        if (enabled) window.addFlags(flag);
        else window.clearFlags(flag);
    }

    void addPowerHelp(LinearLayout parent) {
        LinearLayout help = column();
        help.setId(POWER_HELP_ID);
        add(help, text("锁屏后系统省电可能暂停局域网访问。", 13, MUTED, false), 0);
        add(help, button("锁屏运行设置", false, v -> openPowerSettings()), 6);
        updatePowerHelp(help);
        add(parent, help, 10);
    }

    void updatePowerHelp(View help) {
        if (help != null) help.setVisibility(LanKeepAwake.isBatteryExempt(this) ? View.GONE : View.VISIBLE);
    }

    @SuppressLint("BatteryLife")
    private void openPowerSettings() {
        // Incoming LAN connections are the app's core feature. Only request this after an explicit tap.
        Uri app = Uri.fromParts("package", getPackageName(), null);
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app));
        }
    }

    private View albumCard(AlbumStore.Album album) {
        ShareService.State share = ShareService.state(album.id());
        LinearLayout card = card();
        card.setPadding(dp(14), dp(10), dp(8), dp(10));
        LinearLayout line = row();
        LinearLayout info = column();
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setMinimumHeight(dp(48));
        TextView name = text(album.name(), 18, TEXT, true);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        add(info, name, 0);
        String access = album.locked() ? "需密码访问" : "凭链接访问";
        String state = share.starting() ? "正在准备分享" : share.active() ? "分享中" : "";
        add(info, text(state.isEmpty() ? access : state + " · " + access, 12,
                share.active() ? ACCENT : MUTED, false), 3);
        info.setFocusable(true);
        info.setOnClickListener(v -> openAlbum(album.id()));
        line.addView(info, weighted(0));
        String secondary = share.active() && !share.starting() ? "查看分享二维码" : null;
        TextView more = toolButton("⋯", album.name() + "的相册选项", v ->
                showAlbumMenu(v, () -> editAlbum(album), secondary, () -> sharing(album)));
        more.setTextSize(21);
        line.addView(more, new LinearLayout.LayoutParams(dp(44), -2));
        add(card, line, 0);
        if (share.error() != null) add(card, text(share.error(), 12, ERROR, false), 4);
        return card;
    }

    void showAlbumMenu(View anchor, Runnable edit, String secondaryLabel, Runnable secondary) {
        String[] labels = secondaryLabel == null
                ? new String[]{"编辑相册"} : new String[]{"编辑相册", secondaryLabel};
        showMenu(anchor, labels, index -> {
            if (index == 0) edit.run();
            else secondary.run();
        });
    }

    private void showMenu(View anchor, String[] labels, IntConsumer select) {
        ListPopupWindow popup = new ListPopupWindow(this);
        popup.setAnchorView(anchor);
        popup.setDropDownGravity(Gravity.END);
        popup.setModal(true);
        popup.setWidth(Math.min(dp(184), getResources().getDisplayMetrics().widthPixels - dp(24)));
        popup.setBackgroundDrawable(shape(SURFACE, LINE, 10));
        popup.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView item = recycled == null ? text("", 15, TEXT, false) : (TextView) recycled;
                item.setText(getItem(position));
                item.setMinHeight(dp(48));
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.setPadding(dp(14), dp(4), dp(14), dp(4));
                return item;
            }
        });
        popup.setOnItemClickListener((list, row, position, id) -> {
            popup.dismiss();
            select.accept(position);
        });
        popup.show();
    }

    void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED && !getPreferences(MODE_PRIVATE).getBoolean("notificationAsked", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("notificationAsked", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_REQUEST);
        }
    }

    void sharing(AlbumStore.Album album) {
        sharePanel.sharing(album);
    }

    void copy(String label, String value) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(label, value));
        if (Build.VERSION.SDK_INT < 33) toast("已复制" + label);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        albumForm.onActivityResult(request, result, data);
    }

    void editAlbum(AlbumStore.Album album) {
        albumForm.edit(album);
    }

    EditText editText(String hint, int length, int type) {
        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setHint(hint);
        edit.setInputType(type);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        edit.setTextSize(16);
        return edit;
    }

    TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setLineSpacing(dp(2), 1);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    TextView button(String label, boolean primary, View.OnClickListener action) {
        int foreground = primary ? INK : TEXT;
        TextView button = text(label, 14, foreground, true);
        button.setTextColor(new ColorStateList(
                new int[][] { {-android.R.attr.state_enabled}, {} },
                new int[] { ColorUtils.setAlphaComponent(foreground, 128), foreground }));
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(48));
        button.setPadding(dp(14), dp(7), dp(14), dp(7));
        button.setBackground(buttonBackground(primary ? ACCENT : 0xff262a31, Color.TRANSPARENT, 8));
        button.setFocusable(true);
        button.setOnClickListener(action);
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        return button;
    }

    RippleDrawable buttonBackground(int fill, int border, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(fill == ACCENT ? 0x33000000 : 0x24ffffff),
                shape(fill, border, radius), null);
    }

    TextView compactButton(String label, boolean primary, View.OnClickListener action) {
        TextView button = button(label, primary, action);
        button.setMinHeight(dp(44));
        button.setBackground(new InsetDrawable(button.getBackground(), 0, dp(4), 0, dp(4)));
        button.setPadding(dp(8), dp(3), dp(8), dp(3));
        return button;
    }

    TextView toolButton(String label, String description, View.OnClickListener action) {
        TextView tool = button(label, false, action);
        tool.setMinHeight(dp(44));
        tool.setContentDescription(description);
        tool.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24ffffff), null, shape(Color.WHITE, 0, 8)));
        tool.setPadding(0, 0, 0, 0);
        return tool;
    }

    int screenGutterDp() {
        return getResources().getConfiguration().screenWidthDp < 600 ? 12 : 20;
    }

    LinearLayout card() {
        LinearLayout view = column();
        view.setPadding(dp(16), dp(15), dp(16), dp(15));
        view.setBackground(shape(SURFACE, Color.TRANSPARENT, 12));
        return view;
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    LinearLayout.LayoutParams weighted(int left) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.leftMargin = dp(left);
        return params;
    }

    LinearLayout.LayoutParams centered(int size, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(size), dp(size));
        params.gravity = Gravity.CENTER_HORIZONTAL;
        params.topMargin = dp(top);
        return params;
    }

    GradientDrawable shape(int fill, int stroke, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        shape.setStroke(dp(1), stroke);
        return shape;
    }

    int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
