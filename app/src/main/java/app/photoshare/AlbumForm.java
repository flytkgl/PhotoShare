package app.photoshare;

import static app.photoshare.MainActivity.*;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.UUID;

/** New/edit album dialog, the folder picker round-trip and album removal. */
final class AlbumForm {
    static final int FOLDER_REQUEST = 1;

    private final MainActivity activity;
    private final AlbumStore store;
    private String editId;
    private boolean createChild;

    AlbumForm(MainActivity activity, AlbumStore store) {
        this.activity = activity;
        this.store = store;
    }

    void restore(Bundle saved) {
        editId = saved.getString("editId");
        createChild = saved.getBoolean("createChild");
    }

    void save(Bundle out) {
        out.putString("editId", editId);
        out.putBoolean("createChild", createChild);
    }

    void create() {
        chooseFolder(null);
    }

    void edit(AlbumStore.Album album) {
        showEditor(album, album.folder(), null);
    }

    private void chooseFolder(String albumId) {
        new AlertDialog.Builder(activity).setTitle(albumId == null ? "新建相册" : "更换相册文件夹")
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
        if (album != null) pick.putExtra(DocumentsContract.EXTRA_INITIAL_URI, AlbumMedia.directory(album.folder()));
        try {
            activity.startActivityForResult(pick, FOLDER_REQUEST);
        } catch (android.content.ActivityNotFoundException failure) {
            activity.toast("这台设备没有可用的文件夹选择器。");
        }
    }

    void onActivityResult(int request, int result, Intent data) {
        if (request != FOLDER_REQUEST) return;
        AlbumStore.Album previous = editId == null ? null : store.find(editId);
        editId = null;
        boolean create = createChild;
        createChild = false;
        if (result != android.app.Activity.RESULT_OK || data == null || data.getData() == null) {
            if (previous != null) showEditor(previous, previous.folder(), null);
            return;
        }
        Uri folder = data.getData();
        try {
            showEditor(previous, folder, AlbumMedia.folderName(activity.getContentResolver(), folder), create, data.getFlags());
        } catch (RuntimeException failure) {
            activity.toast("无法打开此文件夹。");
        }
    }

    private void showEditor(AlbumStore.Album previous, Uri folder, String folderName) {
        showEditor(previous, folder, folderName, false, 0);
    }

    private void showEditor(AlbumStore.Album previous, Uri folder, String folderName, boolean create, int grantFlags) {
        LinearLayout fields = activity.column();
        fields.setPadding(activity.dp(22), activity.dp(8), activity.dp(22), activity.dp(4));
        EditText title = activity.editText("相册名称", 55, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        title.setText(previous == null ? (create ? "" : folderName) : previous.name());
        activity.add(fields, title, 0);
        Runnable changeFolder = previous == null ? null : () -> chooseFolder(previous.id());
        if (folderName != null) {
            String info = create ? "在「" + folderName + "」里新建与相册同名的文件夹。" : "文件夹  ·  " + folderName;
            activity.add(fields, activity.text(info, 13, MUTED, false), 5);
        }
        TextView change = changeFolder == null ? null : activity.button("更换文件夹", false, null);
        if (change != null) activity.add(fields, change, 6);

        RadioGroup access = new RadioGroup(activity);
        RadioButton publicLink = radio("凭链接访问");
        RadioButton locked = radio(previous != null && previous.locked() ? "保留当前密码" : "设置访问密码");
        access.addView(publicLink);
        access.addView(locked);
        access.check(previous != null && previous.locked() ? locked.getId() : publicLink.getId());
        activity.add(fields, access, 8);
        EditText password = activity.editText(previous != null && previous.locked() ? "新密码（留空保留当前密码）" : "访问密码", 80,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        activity.add(fields, password, 0);
        password.setVisibility(locked.isChecked() ? View.VISIBLE : View.GONE);
        access.setOnCheckedChangeListener((group, checked) -> password.setVisibility(checked == locked.getId() ? View.VISIBLE : View.GONE));

        ScrollView form = new ScrollView(activity);
        form.addView(fields);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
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
                    activity.getContentResolver().takePersistableUriPermission(AlbumMedia.grant(folder), accessFlags);
                    if (create) selected = AlbumMedia.createFolder(activity.getContentResolver(), folder, name);
                } catch (IllegalArgumentException failure) {
                    title.setError("请输入可用作文件夹名称的相册名");
                    releaseUnused(folder);
                    return;
                } catch (SecurityException failure) {
                    activity.toast("无法取得文件夹权限，请选择可写的本机存储位置。");
                    releaseUnused(folder);
                    return;
                } catch (java.io.IOException failure) {
                    activity.toast("无法新建文件夹，请选择另一个本机存储位置。");
                    releaseUnused(folder);
                    return;
                }
            }
            AlbumStore.Album replacement = new AlbumStore.Album(id, name, selected, verifier);
            if (!store.save(replacement)) {
                if (folderName != null) releaseUnused(folder);
                activity.toast("保存失败，请重试。");
                return;
            }
            if (previous != null && !replacement.equals(previous)) {
                stopServices(previous);
                if (!previous.folder().equals(selected)) releaseUnused(previous.folder());
            }
            dialog.dismiss();
            activity.openAlbum(id);
        });
    }

    private void confirmRemove(AlbumStore.Album album) {
        new AlertDialog.Builder(activity).setTitle("删除相册？").setMessage("只移除「" + album.name() + "」的相册记录，文件夹里的照片会保留。")
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) -> {
                    if (!store.remove(album)) {
                        activity.toast("删除失败，请重试。");
                        return;
                    }
                    stopServices(album);
                    AutoEdit.choose(activity, album.id(), null);
                    EditStore.get(activity).forget(album.id());
                    releaseUnused(album.folder());
                    activity.openAlbum(null);
                }).show();
    }

    private void stopServices(AlbumStore.Album album) {
        ShareService.stop(activity, album.id());
        CameraService.albumChanged(activity, album.id());
    }

    private void releaseUnused(Uri folder) {
        Uri grant = AlbumMedia.grant(folder);
        for (AlbumStore.Album album : store.all()) {
            if (AlbumMedia.grant(album.folder()).equals(grant)) return;
        }
        for (android.content.UriPermission permission : activity.getContentResolver().getPersistedUriPermissions()) {
            if (!permission.getUri().equals(grant)) continue;
            int mode = (permission.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                    | (permission.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
            try { activity.getContentResolver().releasePersistableUriPermission(grant, mode); }
            catch (SecurityException ignored) { /* The provider may have revoked access already. */ }
        }
    }

    private RadioButton radio(String label) {
        RadioButton button = new RadioButton(activity);
        button.setId(View.generateViewId());
        button.setText(label);
        button.setMinHeight(activity.dp(45));
        return button;
    }
}
