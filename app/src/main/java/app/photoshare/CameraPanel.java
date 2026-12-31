package app.photoshare;

import static app.photoshare.MainActivity.*;

import android.app.AlertDialog;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** "拍摄" tab: camera FTP setup, connection state and album auto-edit preset. */
final class CameraPanel {
    private final AlbumWorkbench bench;
    private final MainActivity activity;
    private final AlbumStore store;

    CameraPanel(AlbumWorkbench bench) {
        this.bench = bench;
        this.activity = bench.activity;
        this.store = bench.store;
    }

    void show(LinearLayout screen, AlbumStore.Album album, CameraService.State camera) {
        CameraProfile profile = CameraProfile.load(activity);
        boolean own = album.id().equals(camera.album());
        boolean active = own && camera.active();
        boolean pending = album.id().equals(camera.pendingAlbum());
        LinearLayout panel = activity.card();
        activity.add(panel, activity.text("相机 FTP", 21, TEXT, true), 0);
        if (bench.folder != null && bench.folder.error() == null) addSetting(panel, "收图文件夹", bench.folder.path());
        showAutoEdit(panel, album);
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
        activity.add(panel, activity.text(profile.name() + "  ·  " + status, 14, active || pending ? ACCENT : MUTED, true), 7);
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
        if (bench.folder != null && !bench.folder.writable()) {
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
            activity.add(panel, activity.text("最新收图  ·  " + camera.last(), 14, ACCENT, true), 13);
        }
        LinearLayout actions = activity.row();
        actions.addView(activity.button("编辑相机", false, v -> editCamera(profile)), activity.weighted(0));
        TextView start = activity.button(active ? "停止 FTP" : pending ? "等待切换…" : "启动 FTP", !active, v -> {
            if (active) CameraService.stop(activity);
            else startCamera(album);
        });
        start.setEnabled(!bench.cameraRequested && !pending);
        actions.addView(start, activity.weighted(8));
        activity.add(panel, actions, 14);
        if (camera.host() != null) {
            activity.add(panel, activity.button("复制连接参数", false, v -> activity.copy("FTP 参数",
                    "地址 " + camera.host() + "\n端口 " + profile.port() + "\n用户名 " + profile.username()
                            + "\n密码 " + profile.password() + "\n目标目录 /")), 8);
        }
        if (active && camera.host() != null) activity.addPowerHelp(panel);
        activity.add(screen, panel, 14);
        bench.showEditProgress(screen, album);
    }

    private void showAutoEdit(LinearLayout panel, AlbumStore.Album album) {
        String selected = AutoEdit.selected(activity, album.id());
        LinearLayout row = activity.row();
        TextView title = activity.text("自动修图", 16, TEXT, true);
        row.addView(title, activity.weighted(0));
        android.widget.Switch toggle = new android.widget.Switch(activity);
        toggle.setContentDescription("自动修图");
        toggle.setChecked(selected != null);
        toggle.setOnClickListener(view -> {
            if (toggle.isChecked()) {
                toggle.setChecked(false);
                chooseAutoPreset(album);
            } else {
                AutoEdit.choose(activity, album.id(), null);
                activity.render();
            }
        });
        row.addView(toggle, new LinearLayout.LayoutParams(-2, activity.dp(44)));
        activity.add(panel, row, 10);
        TextView choose = activity.button(selected == null ? "选择修图预设" : "修图预设  ·  " + selected + "   ›", false,
                v -> chooseAutoPreset(album));
        choose.setSingleLine(true);
        choose.setEllipsize(TextUtils.TruncateAt.END);
        activity.add(panel, choose, 0);
        String hint = selected == null ? "选择预设后，仅处理本相册新收到的照片。可在修图页保存自己的预设。" :
                "FTP 收图后自动生成成片，保留原片。跳过 RAW，关闭后已排队的照片会继续处理。";
        activity.add(panel, activity.text(hint, 13, MUTED, false), 7);
    }

    private void chooseAutoPreset(AlbumStore.Album album) {
        ColorPresets library = new ColorPresets(activity);
        List<String> names = new ArrayList<>(library.custom.keySet());
        names.addAll(library.defaults.keySet());
        int selected = names.indexOf(AutoEdit.selected(activity, album.id()));
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("自动修图 · 选择预设")
                .setSingleChoiceItems(names.toArray(new String[0]), selected, null)
                .setNegativeButton("取消", null)
                .setPositiveButton(selected < 0 ? "启用" : "确定", (a, b) -> {
                    int position = ((AlertDialog) a).getListView().getCheckedItemPosition();
                    if (position < 0) return;
                    AutoEdit.choose(activity, album.id(), names.get(position));
                    activity.render();
                }).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(selected >= 0);
        dialog.getListView().setOnItemClickListener((list, v, pos, item) ->
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true));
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
        bench.cameraRequested = true;
        try {
            CameraService.start(activity, album.id());
            activity.requestNotifications();
        } catch (RuntimeException failure) {
            bench.cameraRequested = false;
            activity.toast("无法启动相机 FTP 服务。");
        }
        activity.render();
    }
}
