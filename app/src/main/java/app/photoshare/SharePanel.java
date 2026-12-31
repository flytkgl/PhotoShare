package app.photoshare;

import static app.photoshare.MainActivity.*;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.nfc.NfcAdapter;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

/** Album sharing: local share service state, QR/link dialog, NFC hand-off and keep-screen-on. */
final class SharePanel {
    private final MainActivity activity;
    private final AlbumStore store;
    private final NfcShare nfcShare;

    private String pendingShareAlbum;
    private AlertDialog shareDialog;
    private String shareDialogAlbum;
    private String shareDialogUrl;
    private AlertDialog enlargedQr;
    private Switch shareScreenSwitch;
    private TextView shareCaption;
    private boolean nfcReadObserved;
    private boolean resumed;

    private final BroadcastReceiver nfcChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            updateNfcShare();
        }
    };

    private final Runnable changed;

    SharePanel(MainActivity activity, AlbumStore store) {
        this.activity = activity;
        this.store = store;
        this.nfcShare = new NfcShare(activity);
        this.changed = () -> {
            activity.render();
            showIfReady();
            activity.updateShareScreen();
        };
    }

    void restore(Bundle saved) {
        pendingShareAlbum = saved.getString("pendingShareAlbum");
    }

    void save(Bundle out) {
        out.putString("pendingShareAlbum", shareDialog == null ? pendingShareAlbum : shareDialogAlbum);
    }

    void start() {
        ShareService.observe(changed);
        if (nfcShare.supported()) activity.registerReceiver(nfcChanged, new IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED));
    }

    void stop() {
        ShareService.unobserve(changed);
        if (nfcShare.supported()) activity.unregisterReceiver(nfcChanged);
    }

    void resume() {
        resumed = true;
        showIfReady();
        updateNfcShare();
        activity.updatePowerHelp(activity.findViewById(POWER_HELP_ID));
        if (shareDialog != null) activity.updatePowerHelp(shareDialog.findViewById(POWER_HELP_ID));
    }

    void pause() {
        resumed = false;
        nfcReadObserved = false;
        nfcShare.stop();
    }

    void destroy() {
        nfcShare.stop();
        if (enlargedQr != null) enlargedQr.dismiss();
        if (shareDialog != null) shareDialog.dismiss();
    }

    void sharing(AlbumStore.Album album) {
        ShareService.State share = ShareService.state(album.id());
        if (share.active()) {
            pendingShareAlbum = album.id();
            showIfReady();
            return;
        }
        new AlertDialog.Builder(activity).setTitle("分享相册")
                .setMessage(album.locked() ? "同一局域网的访客打开链接后需输入相册密码。"
                        : "同一局域网的访客可凭链接查看和下载照片。")
                .setNegativeButton("取消", null).setPositiveButton("开始分享", (dialog, action) -> startShare(album)).show();
    }

    private void startShare(AlbumStore.Album album) {
        pendingShareAlbum = album.id();
        try {
            ShareService.start(activity, album.id());
        } catch (RuntimeException failure) {
            pendingShareAlbum = null;
            activity.render();
            activity.toast("无法启动后台分享，请重试。");
            return;
        }
        activity.requestNotifications();
    }

    void updateShareScreen() {
        if (shareScreenSwitch != null) shareScreenSwitch.setChecked(ShareService.keepScreenOn());
        if (shareDialog != null) activity.applyShareScreen(shareDialog.getWindow());
        if (enlargedQr != null) activity.applyShareScreen(enlargedQr.getWindow());
    }

    private View shareCard(String albumId, ShareService.State share) {
        LinearLayout card = activity.card();
        card.setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10));
        activity.add(card, activity.text(share.name(), 20, TEXT, true), 0);
        AlbumStore.Album album = store.find(albumId);
        String count = "正在分享 · " + share.count() + " 张照片";
        activity.add(card, activity.text(album != null && album.locked() ? count + " · 需要密码" : count, 12, MUTED, false), 3);
        Bitmap qr = createQr(share.url());
        if (qr != null) {
            int size = activity.getResources().getConfiguration().screenHeightDp < 580 ? 132 : 154;
            card.addView(qrView(qr, size), activity.centered(size, 9));
            shareCaption = activity.text("同一局域网内扫码查看", 13, MUTED, false);
            shareCaption.setGravity(Gravity.CENTER);
            activity.add(card, shareCaption, 5);
        }
        TextView link = activity.text(share.url(), 12, MUTED, false);
        link.setTypeface(Typeface.MONOSPACE);
        link.setTextIsSelectable(true);
        link.setPadding(activity.dp(8), activity.dp(6), activity.dp(8), activity.dp(6));
        link.setBackground(activity.shape(BG, LINE, 9));
        activity.add(card, link, 8);
        LinearLayout actions = activity.row();
        actions.addView(activity.compactButton("复制链接", false, v -> activity.copy("相册链接", share.url())), activity.weighted(0));
        actions.addView(activity.compactButton("分享链接", true, v -> send(share)), activity.weighted(6));
        activity.add(card, actions, 6);

        shareScreenSwitch = new Switch(activity);
        shareScreenSwitch.setText("分享时保持屏幕常亮");
        shareScreenSwitch.setTextSize(14);
        shareScreenSwitch.setTextColor(TEXT);
        shareScreenSwitch.setMinHeight(activity.dp(44));
        shareScreenSwitch.setChecked(ShareService.keepScreenOn());
        shareScreenSwitch.setOnCheckedChangeListener((view, checked) -> ShareService.setKeepScreenOn(checked));
        activity.add(card, shareScreenSwitch, 3);
        activity.addPowerHelp(card);
        return card;
    }

    private void showIfReady() {
        if (shareDialog != null && !shareDialogUrl.equals(ShareService.state(shareDialogAlbum).url())) {
            nfcShare.stop();
            if (enlargedQr != null) enlargedQr.dismiss();
            shareDialog.dismiss();
        }
        String albumId = pendingShareAlbum;
        if (!resumed || activity.isFinishing() || shareDialog != null || albumId == null) return;
        ShareService.State share = ShareService.state(albumId);
        if (share.url() == null) return;

        pendingShareAlbum = null;
        ScrollView holder = new ScrollView(activity);
        holder.addView(shareCard(albumId, share));
        AlertDialog dialog = new AlertDialog.Builder(activity).setView(holder)
                .setNeutralButton("停止分享", (view, which) -> ShareService.stop(activity, albumId))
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
        activity.applyShareScreen(dialog.getWindow());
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
        ImageView image = new ImageView(activity);
        image.setImageBitmap(qr);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackground(activity.shape(0xffffffff, 0xffffffff, 10));
        image.setClipToOutline(true);
        image.setContentDescription(size < 200 ? "相册分享二维码，点击放大" : "相册分享二维码");
        if (size < 200) image.setOnClickListener(v -> {
            LinearLayout holder = activity.column();
            int large = Math.min(288, Math.max(210, activity.getResources().getConfiguration().screenWidthDp - 76));
            holder.addView(qrView(qr, large), activity.centered(large, 14));
            AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("扫码打开相册").setView(holder)
                    .setPositiveButton("关闭", null).create();
            enlargedQr = dialog;
            dialog.setOnDismissListener(ignored -> {
                if (enlargedQr == dialog) enlargedQr = null;
            });
            dialog.show();
            activity.applyShareScreen(dialog.getWindow());
        });
        return image;
    }

    private void send(ShareService.State share) {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "「" + share.name() + "」\n" + share.url() + "\n请在同一局域网内打开。");
        activity.startActivity(Intent.createChooser(send, "分享相册链接"));
    }
}
