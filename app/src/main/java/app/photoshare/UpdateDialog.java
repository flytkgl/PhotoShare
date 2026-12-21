package app.photoshare;

import static app.photoshare.MainActivity.MUTED;
import static app.photoshare.MainActivity.TEXT;

import android.app.AlertDialog;
import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class UpdateDialog {
    private static final String PENDING_APK = "pendingInstall";
    private final MainActivity activity;
    private final SharedPreferences updateState;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AlertDialog dialog;
    private TextView status;
    private ScrollView notesScroll;
    private TextView notes;
    private ProgressBar progress;
    private Future<?> job;
    private File apk;
    private boolean apkHandedOff;
    private boolean foreground;
    private boolean installPending;
    private boolean awaitingPermission;

    UpdateDialog(MainActivity activity) {
        this.activity = activity;
        updateState = activity.getSharedPreferences("updates", MainActivity.MODE_PRIVATE);
    }

    void show() {
        if (dialog != null) return;
        showWindow();
        check();
    }

    private void showWindow() {
        LinearLayout panel = activity.column();
        panel.setPadding(activity.dp(24), activity.dp(12), activity.dp(24), activity.dp(8));
        status = activity.text("", 14, TEXT, false);
        activity.add(panel, status, 0);
        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        activity.add(panel, progress, 8);
        notes = activity.text("", 14, MUTED, false);
        notesScroll = new ScrollView(activity);
        notesScroll.addView(notes);
        activity.add(panel, notesScroll, 12);

        AlertDialog window = new AlertDialog.Builder(activity).setTitle("检查更新").setView(panel)
                .setNegativeButton("关闭", null).setPositiveButton("重试", null).create();
        dialog = window;
        window.setOnDismissListener(ignored -> {
            if (dialog == window) clear(false);
        });
        window.show();
    }

    @SuppressWarnings("deprecation")
    private void check() {
        AlertDialog window = dialog;
        notesScroll.setVisibility(View.GONE);
        busy("正在连接 GitHub…");
        job = worker.submit(() -> {
            try {
                PackageInfo installed = activity.getPackageManager().getPackageInfo(
                        activity.getPackageName(), GitHubUpdates.signingFlags());
                GitHubUpdates.Release release = GitHubUpdates.check(installed.versionName);
                activity.runOnUiThread(() -> {
                    if (!isOpen(window)) return;
                    if (release == null) finish("当前已是最新版本（" + installed.versionName + "）。");
                    else showRelease(installed, release);
                });
            } catch (GitHubUpdates.Failure failure) {
                activity.runOnUiThread(() -> report(window, failure.getMessage(), this::check));
            } catch (IOException | PackageManager.NameNotFoundException failure) {
                activity.runOnUiThread(() -> report(window, "检查更新失败，请确认能访问 GitHub 后重试。", this::check));
            }
        });
    }

    private void showRelease(PackageInfo installed, GitHubUpdates.Release release) {
        dialog.setTitle("发现新版本 " + release.version());
        finish("当前版本 " + installed.versionName + "  ·  " + sizeLabel(release.size()));
        notes.setText(release.notes().isEmpty() ? "这次发布暂无更新说明。" : release.notes());
        notesScroll.setVisibility(View.VISIBLE);
        action("下载更新", () -> download(installed, release));
    }

    private void download(PackageInfo installed, GitHubUpdates.Release release) {
        AlertDialog window = dialog;
        busy("正在下载… 0%");
        progress.setIndeterminate(false);
        progress.setProgress(0);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText("取消下载");
        job = worker.submit(() -> {
            try {
                File downloaded = GitHubUpdates.download(activity.getApplicationContext(), release, installed,
                        percent -> activity.runOnUiThread(() -> {
                            if (!isOpen(window)) return;
                            progress.setProgress(percent);
                            status.setText(percent == 100 ? "下载完成，正在校验…" : "正在下载… " + percent + "%");
                        }));
                activity.runOnUiThread(() -> {
                    if (!isOpen(window)) {
                        downloaded.delete();
                        return;
                    }
                    apk = downloaded;
                    finish("下载完成，安装包已校验。");
                    action("安装更新", this::install);
                    install();
                });
            } catch (GitHubUpdates.Failure failure) {
                activity.runOnUiThread(() -> report(window, failure.getMessage(), () -> download(installed, release)));
            } catch (IOException failure) {
                activity.runOnUiThread(() -> report(window, "下载失败，请检查网络和可用空间后重试。",
                        () -> download(installed, release)));
            }
        });
    }

    void resume() {
        foreground = true;
        if (awaitingPermission) {
            awaitingPermission = false;
            if (activity.getPackageManager().canRequestPackageInstalls()) installPending = true;
        } else if (dialog == null) {
            restoreInstall();
        }
        if (installPending) install();
    }

    void pause() { foreground = false; }

    private void restoreInstall() {
        String name = updateState.getString(PENDING_APK, "");
        if (name.isEmpty()) return;
        File candidate = new File(new File(activity.getCacheDir(), "updates"), name);
        if (!name.startsWith("PhotoShare-") || !name.endsWith(".apk") || !candidate.getName().equals(name)
                || !candidate.isFile()
                || candidate.lastModified() < System.currentTimeMillis() - GitHubUpdates.APK_CACHE_AGE) {
            updateState.edit().remove(PENDING_APK).apply();
            return;
        }
        apk = candidate;
        showWindow();
        dialog.setTitle("安装更新");
        finish("下载完成，安装包已校验。");
        action("安装更新", this::install);
        installPending = activity.getPackageManager().canRequestPackageInstalls();
    }

    @SuppressLint("ApplySharedPref")
    private void install() {
        if (apk == null) return;
        installPending = !foreground;
        if (!foreground) return;
        try {
            if (!activity.getPackageManager().canRequestPackageInstalls()) {
                status.setText("请允许近享相册安装应用，返回后会打开系统安装界面。");
                awaitingPermission = true;
                // Persist before leaving the app because Android may recreate the process during authorization.
                updateState.edit().putString(PENDING_APK, apk.getName()).commit();
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", activity.getPackageName(), null)));
                return;
            }
            Uri uri = UpdateFileProvider.getUriForFile(activity, activity.getPackageName() + ".updates", apk);
            activity.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(uri, GitHubUpdates.APK_TYPE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            apkHandedOff = true;
            updateState.edit().remove(PENDING_APK).apply();
            status.setText("请在系统安装界面确认更新。");
        } catch (ActivityNotFoundException | SecurityException | IllegalArgumentException unavailable) {
            awaitingPermission = false;
            status.setText("无法打开系统安装界面，请检查安装权限后重试。");
        }
    }

    private void busy(String message) {
        status.setText(message);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        action(null, null);
    }

    private void finish(String message) {
        status.setText(message);
        progress.setVisibility(View.GONE);
        action(null, null);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText("关闭");
    }

    private void action(String label, Runnable click) {
        var button = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        button.setVisibility(label == null ? View.GONE : View.VISIBLE);
        button.setText(label);
        button.setOnClickListener(click == null ? null : v -> click.run());
    }

    private void report(AlertDialog window, String message, Runnable retry) {
        if (!isOpen(window)) return;
        finish(message);
        action("重试", retry);
    }

    private boolean isOpen(AlertDialog window) { return window == dialog && window.isShowing(); }

    private String sizeLabel(long bytes) {
        return android.text.format.Formatter.formatShortFileSize(activity, bytes);
    }

    private void clear(boolean preservePending) {
        dialog = null;
        if (job != null) job.cancel(true);
        job = null;
        if (apk != null && !preservePending) {
            if (!apkHandedOff) apk.delete();
            updateState.edit().remove(PENDING_APK).apply();
        }
        apk = null;
        apkHandedOff = false;
        installPending = false;
        awaitingPermission = false;
    }

    void destroy() {
        AlertDialog window = dialog;
        clear(awaitingPermission);
        if (window != null) window.dismiss();
        worker.shutdownNow();
    }
}
