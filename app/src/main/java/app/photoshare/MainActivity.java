package app.photoshare;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.nfc.NfcAdapter;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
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
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.graphics.ColorUtils;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.util.UUID;
import java.util.function.IntConsumer;

public final class MainActivity extends Activity {
    private static final int FOLDER_REQUEST = 1;
    private static final int NOTIFICATION_REQUEST = 2;
    private static final int POWER_HELP_ID = View.generateViewId();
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
    private String editId;
    private boolean createChild;
    private boolean resumed;
    private String pendingShareAlbum;
    private AlertDialog shareDialog;
    private String shareDialogAlbum;
    private String shareDialogUrl;
    private AlertDialog enlargedQr;
    private Switch shareScreenSwitch;
    private TextView shareCaption;
    private NfcShare nfcShare;
    private boolean nfcReadObserved;
    private AlbumWorkbench workbench;
    private UpdateDialog updates;

    private final BroadcastReceiver nfcChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            updateNfcShare();
        }
    };

    private final Runnable reviewViewportChanged = () -> {
        if (content.isLayoutRequested()) return;
        int height = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
        if (height <= 0) return;
        int top = scroll.getScrollY() + scroll.getPaddingTop() - content.getTop();
        workbench.onViewportChanged(top, height, content.getHeight());
    };

    private final Runnable shareChanged = () -> {
        render();
        showShareIfReady();
        updateShareScreen();
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new AlbumStore(this);
        nfcShare = new NfcShare(this);
        CameraProfile.load(this);
        workbench = new AlbumWorkbench(this, store, saved);
        updates = new UpdateDialog(this);
        if (saved != null) {
            editId = saved.getString("editId");
            createChild = saved.getBoolean("createChild");
            pendingShareAlbum = saved.getString("pendingShareAlbum");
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
        ShareService.observe(shareChanged);
        if (nfcShare.supported()) registerReceiver(nfcChanged, new IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED));
        workbench.start();
        // Resume a confirmed batch after Android stopped the process or timed out a data-sync service.
        new Thread(()->{
            if(EditStore.get(this).pending(null))runOnUiThread(()->{
                if(!isFinishing() && !isDestroyed())try{EditService.start(this);}
                catch(RuntimeException unavailable){toast("生成任务暂停，请重新打开相册");}
            });
        },"edit-recovery").start();
        render();
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        resumed = true;
        updates.resume();
        showShareIfReady();
        updateNfcShare();
        updateShareScreen();
        updatePowerHelp(findViewById(POWER_HELP_ID));
        if (shareDialog != null) updatePowerHelp(shareDialog.findViewById(POWER_HELP_ID));
    }

    @Override protected void onPause() {
        resumed = false;
        updates.pause();
        nfcReadObserved = false;
        nfcShare.stop();
        super.onPause();
    }

    @Override protected void onStop() {
        ShareService.unobserve(shareChanged);
        if (nfcShare.supported()) unregisterReceiver(nfcChanged);
        workbench.stop();
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("editId", editId);
        out.putBoolean("createChild", createChild);
        out.putString("pendingShareAlbum", shareDialog == null ? pendingShareAlbum : shareDialogAlbum);
        workbench.save(out);
    }

    @Override protected void onDestroy() {
        nfcShare.stop();
        scroll.removeCallbacks(reviewViewportChanged);
        if (enlargedQr != null) enlargedQr.dismiss();
        if (shareDialog != null) shareDialog.dismiss();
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
        brand.addView(compactButton("＋ 新建相册", true, v -> chooseFolder(null)));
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

    private View shareCard(String albumId, ShareService.State share) {
        LinearLayout card = card();
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        add(card, text(share.name(), 20, TEXT, true), 0);
        AlbumStore.Album album = store.find(albumId);
        String count = "正在分享 · " + share.count() + " 张照片";
        add(card, text(album != null && album.locked() ? count + " · 需要密码" : count, 12, MUTED, false), 3);
        Bitmap qr = createQr(share.url());
        if (qr != null) {
            int size = getResources().getConfiguration().screenHeightDp < 580 ? 132 : 154;
            card.addView(qrView(qr, size), centered(size, 9));
            shareCaption = text("同一局域网内扫码查看", 13, MUTED, false);
            shareCaption.setGravity(Gravity.CENTER);
            add(card, shareCaption, 5);
        }
        TextView link = text(share.url(), 12, MUTED, false);
        link.setTypeface(Typeface.MONOSPACE);
        link.setTextIsSelectable(true);
        link.setPadding(dp(8), dp(6), dp(8), dp(6));
        link.setBackground(shape(BG, LINE, 9));
        add(card, link, 8);
        LinearLayout actions = row();
        actions.addView(compactButton("复制链接", false, v -> copy("相册链接", share.url())), weighted(0));
        actions.addView(compactButton("分享链接", true, v -> send(share)), weighted(6));
        add(card, actions, 6);

        shareScreenSwitch = new Switch(this);
        shareScreenSwitch.setText("分享时保持屏幕常亮");
        shareScreenSwitch.setTextSize(14);
        shareScreenSwitch.setTextColor(TEXT);
        shareScreenSwitch.setMinHeight(dp(44));
        shareScreenSwitch.setChecked(ShareService.keepScreenOn());
        shareScreenSwitch.setOnCheckedChangeListener((view, checked) -> ShareService.setKeepScreenOn(checked));
        add(card, shareScreenSwitch, 3);
        addPowerHelp(card);
        return card;
    }

    private void updateShareScreen() {
        if (shareScreenSwitch != null) shareScreenSwitch.setChecked(ShareService.keepScreenOn());
        applyShareScreen(getWindow());
        if (shareDialog != null) applyShareScreen(shareDialog.getWindow());
        if (enlargedQr != null) applyShareScreen(enlargedQr.getWindow());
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

    private void updatePowerHelp(View help) {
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

    private void startShare(AlbumStore.Album album) {
        pendingShareAlbum = album.id();
        try {
            ShareService.start(this, album.id());
        } catch (RuntimeException failure) {
            pendingShareAlbum = null;
            render();
            toast("无法启动后台分享，请重试。");
            return;
        }
        requestNotifications();
    }

    void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED && !getPreferences(MODE_PRIVATE).getBoolean("notificationAsked", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("notificationAsked", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_REQUEST);
        }
    }

    void sharing(AlbumStore.Album album) {
        ShareService.State share = ShareService.state(album.id());
        if (share.active()) {
            pendingShareAlbum = album.id();
            showShareIfReady();
            return;
        }
        new AlertDialog.Builder(this).setTitle("分享相册")
                .setMessage(album.locked() ? "同一局域网的访客打开链接后需输入相册密码。"
                        : "同一局域网的访客可凭链接查看和下载照片。")
                .setNegativeButton("取消", null).setPositiveButton("开始分享", (dialog, action) -> startShare(album)).show();
    }

    private void showShareIfReady() {
        if (shareDialog != null && !shareDialogUrl.equals(ShareService.state(shareDialogAlbum).url())) {
            nfcShare.stop();
            if (enlargedQr != null) enlargedQr.dismiss();
            shareDialog.dismiss();
        }
        String albumId = pendingShareAlbum;
        if (!resumed || isFinishing() || shareDialog != null || albumId == null) return;
        ShareService.State share = ShareService.state(albumId);
        if (share.url() == null) return;

        pendingShareAlbum = null;
        ScrollView holder = new ScrollView(this);
        holder.addView(shareCard(albumId, share));
        AlertDialog dialog = new AlertDialog.Builder(this).setView(holder)
                .setNeutralButton("停止分享", (view, which) -> ShareService.stop(this, albumId))
                .setPositiveButton("关闭", null).create();
        shareDialog = dialog;
        shareDialogAlbum = albumId;
        shareDialogUrl = share.url();
        dialog.setOnDismissListener(ignored -> {
            if (shareDialog == dialog) {
                nfcShare.stop();
                shareDialog = null;
                shareDialogAlbum = null;
                shareDialogUrl = null;
                shareScreenSwitch = null;
                shareCaption = null;
                nfcReadObserved = false;
            }
        });
        dialog.show();
        updateNfcShare();
        applyShareScreen(dialog.getWindow());
    }

    private void updateNfcShare() {
        boolean available = resumed && shareDialog != null && shareDialog.isShowing()
                && shareDialogUrl.equals(ShareService.state(shareDialogAlbum).url())
                && nfcShare.start(shareDialogAlbum, shareDialogUrl,
                        this::showNfcWebReady,
                        () -> showNfcReadStatus("已收到 NFC 读取请求"),
                        () -> showNfcReadStatus("已发送相册链接，请在对方手机查看"),
                        () -> showNfcReadStatus("NFC 读取中断，请扫码查看"));
        if (!available) {
            nfcShare.stop();
            nfcReadObserved = false;
        }
        if (!nfcReadObserved) {
            if (available && nfcShare.webTagReady()) showNfcWebReady();
            else showNfcStatus("同一局域网内扫码查看");
        }
    }

    private void showNfcWebReady() {
        if (!nfcReadObserved) showNfcStatus("同一局域网内扫码，支持的手机也可碰一碰");
    }

    private void showNfcReadStatus(String message) {
        nfcReadObserved = true;
        showNfcStatus(message);
    }

    private void showNfcStatus(String message) {
        if (resumed && shareCaption != null && shareDialog != null && shareDialog.isShowing()) {
            shareCaption.setText(message);
        }
    }

    private Bitmap createQr(String url) {
        try {
            BitMatrix matrix = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 376, 376);
            int size = matrix.getWidth();
            int[] pixels = new int[size * size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) pixels[y * size + x] = matrix.get(x, y) ? 0xff151715 : 0xffffffff;
            }
            return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
        } catch (WriterException failure) {
            return null;
        }
    }

    private ImageView qrView(Bitmap qr, int size) {
        ImageView image = new ImageView(this);
        image.setImageBitmap(qr);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackground(shape(0xffffffff, 0xffffffff, 10));
        image.setClipToOutline(true);
        image.setContentDescription(size < 200 ? "相册分享二维码，点击放大" : "相册分享二维码");
        if (size < 200) image.setOnClickListener(v -> {
            LinearLayout holder = column();
            int large = Math.min(288, Math.max(210, getResources().getConfiguration().screenWidthDp - 76));
            holder.addView(qrView(qr, large), centered(large, 14));
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle("扫码打开相册").setView(holder)
                    .setPositiveButton("关闭", null).create();
            enlargedQr = dialog;
            dialog.setOnDismissListener(ignored -> {
                if (enlargedQr == dialog) enlargedQr = null;
            });
            dialog.show();
            applyShareScreen(dialog.getWindow());
        });
        return image;
    }

    void copy(String label, String value) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(label, value));
        if (Build.VERSION.SDK_INT < 33) toast("已复制" + label);
    }

    private void send(ShareService.State share) {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "「" + share.name() + "」\n" + share.url() + "\n请在同一局域网内打开。");
        startActivity(Intent.createChooser(send, "分享相册链接"));
    }

    private void chooseFolder(String albumId) {
        new AlertDialog.Builder(this).setTitle(albumId == null ? "新建相册" : "更换相册文件夹")
                .setItems(new String[]{"选择已有文件夹", "新建文件夹（先选择存放位置）"}, (dialog, which) -> pickFolder(albumId, which == 1))
                .setNegativeButton("取消", null).show();
    }

    private void pickFolder(String albumId, boolean create) {
        editId = albumId;
        createChild = create;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        AlbumStore.Album album = albumId == null ? null : store.find(albumId);
        if (album != null) pick.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, AlbumMedia.directory(album.folder()));
        try {
            startActivityForResult(pick, FOLDER_REQUEST);
        } catch (android.content.ActivityNotFoundException failure) {
            toast("这台设备没有可用的文件夹选择器。");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != FOLDER_REQUEST) return;
        AlbumStore.Album previous = editId == null ? null : store.find(editId);
        editId = null;
        boolean create = createChild;
        createChild = false;
        if (result != RESULT_OK || data == null || data.getData() == null) {
            if (previous != null) showEditor(previous, previous.folder(), null);
            return;
        }
        Uri folder = data.getData();
        try {
            showEditor(previous, folder, AlbumMedia.folderName(getContentResolver(), folder), create, data.getFlags());
        } catch (RuntimeException failure) {
            toast("无法打开此文件夹。");
        }
    }

    void editAlbum(AlbumStore.Album album) { showEditor(album, album.folder(), null); }

    private void showEditor(AlbumStore.Album previous, Uri folder, String folderName) {
        showEditor(previous, folder, folderName, false, 0);
    }

    private void showEditor(AlbumStore.Album previous, Uri folder, String folderName, boolean create, int grantFlags) {
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(8), dp(22), dp(4));
        EditText title = editText("相册名称", 55, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        title.setText(previous == null ? (create ? "" : folderName) : previous.name());
        add(fields, title, 0);
        Runnable changeFolder = previous == null ? null : () -> chooseFolder(previous.id());
        if (folderName != null) {
            String info = create ? "在「" + folderName + "」里新建与相册同名的文件夹。" : "文件夹  ·  " + folderName;
            add(fields, text(info, 13, MUTED, false), 5);
        }
        TextView change = changeFolder == null ? null : button("更换文件夹", false, null);
        if (change != null) add(fields, change, 6);

        RadioGroup access = new RadioGroup(this);
        RadioButton publicLink = radio("凭链接访问");
        RadioButton locked = radio(previous != null && previous.locked() ? "保留当前密码" : "设置访问密码");
        access.addView(publicLink);
        access.addView(locked);
        access.check(previous != null && previous.locked() ? locked.getId() : publicLink.getId());
        add(fields, access, 8);
        EditText password = editText(previous != null && previous.locked() ? "新密码（留空保留当前密码）" : "访问密码", 80,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        add(fields, password, 0);
        password.setVisibility(locked.isChecked() ? View.VISIBLE : View.GONE);
        access.setOnCheckedChangeListener((group, checked) -> password.setVisibility(checked == locked.getId() ? View.VISIBLE : View.GONE));

        ScrollView form = new ScrollView(this);
        form.addView(fields);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(previous == null ? "新建相册" : "编辑相册").setView(form)
                .setNegativeButton("取消", null).setPositiveButton("保存", null);
        if (previous != null) builder.setNeutralButton("删除", (dialog, which) -> confirmRemove(previous));
        AlertDialog dialog = builder.create();
        dialog.show();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (change != null) change.setOnClickListener(v -> {
            dialog.dismiss();
            changeFolder.run();
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = title.getText().toString().trim();
            if (name.isEmpty()) {
                title.setError("请输入相册名称");
                return;
            }
            String verifier = "";
            if (locked.isChecked()) {
                String supplied = password.getText().toString();
                if (!supplied.isEmpty()) verifier = Password.hash(supplied);
                else if (previous != null && previous.locked()) verifier = previous.password();
                else {
                    password.setError("请输入访问密码");
                    return;
                }
            }
            String id = previous == null ? UUID.randomUUID().toString() : previous.id();
            Uri selected = folder;
            if (folderName != null) {
                try {
                    int accessFlags = grantFlags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    getContentResolver().takePersistableUriPermission(AlbumMedia.grant(folder), accessFlags);
                    if (create) selected = AlbumMedia.createFolder(getContentResolver(), folder, name);
                } catch (IllegalArgumentException failure) {
                    title.setError("请输入可用作文件夹名称的相册名");
                    releaseUnused(folder);
                    return;
                } catch (SecurityException failure) {
                    toast("无法取得文件夹权限，请选择可写的本机存储位置。");
                    releaseUnused(folder);
                    return;
                } catch (java.io.IOException failure) {
                    toast("无法新建文件夹，请选择另一个本机存储位置。");
                    releaseUnused(folder);
                    return;
                }
            }
            AlbumStore.Album replacement = new AlbumStore.Album(id, name, selected, verifier);
            if (!store.save(replacement)) {
                if (folderName != null) releaseUnused(folder);
                toast("保存失败，请重试。");
                return;
            }
            if (previous != null && !replacement.equals(previous)) {
                stopServices(previous);
                if (!previous.folder().equals(selected)) releaseUnused(previous.folder());
            }
            dialog.dismiss();
            openAlbum(id);
        });
    }

    private void confirmRemove(AlbumStore.Album album) {
        new AlertDialog.Builder(this).setTitle("删除相册？").setMessage("只移除「" + album.name() + "」的相册记录，文件夹里的照片会保留。")
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) -> {
                    if (!store.remove(album)) {
                        toast("删除失败，请重试。");
                        return;
                    }
                    stopServices(album);
                    AutoEdit.choose(this,album.id(),null);
                    EditStore.get(this).forget(album.id());
                    releaseUnused(album.folder());
                    openAlbum(null);
                }).show();
    }

    private void stopServices(AlbumStore.Album album) {
        ShareService.stop(this, album.id());
        CameraService.albumChanged(this, album.id());
    }

    private void releaseUnused(Uri folder) {
        Uri grant = AlbumMedia.grant(folder);
        for (AlbumStore.Album album : store.all()) {
            if (AlbumMedia.grant(album.folder()).equals(grant)) return;
        }
        for (android.content.UriPermission permission : getContentResolver().getPersistedUriPermissions()) {
            if (!permission.getUri().equals(grant)) continue;
            int mode = (permission.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                    | (permission.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
            try { getContentResolver().releasePersistableUriPermission(grant, mode); }
            catch (SecurityException ignored) { /* The provider may have revoked access already. */ }
        }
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

    private RadioButton radio(String label) {
        RadioButton button = new RadioButton(this);
        button.setId(View.generateViewId());
        button.setText(label);
        button.setMinHeight(dp(45));
        return button;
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

    private LinearLayout.LayoutParams centered(int size, int top) {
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
