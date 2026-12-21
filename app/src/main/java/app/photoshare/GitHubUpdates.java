package app.photoshare;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

final class GitHubUpdates {
    private static final String REPOSITORY = "flytkgl/PhotoShare";
    private static final URI LATEST = URI.create("https://api.github.com/repos/" + REPOSITORY + "/releases/latest");
    private static final URI DOWNLOADS = URI.create("https://github.com/" + REPOSITORY + "/releases/download/");
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,9}(?:\\.[0-9]{1,9}){1,3}");
    private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-fA-F]{64}");
    private static final int MAX_RELEASE_BYTES = 512 * 1024;
    private static final long MAX_APK_BYTES = 128L * 1024 * 1024;
    static final long APK_CACHE_AGE = 86_400_000L;
    static final String APK_TYPE = "application/vnd.android.package-archive";

    record Release(String version, String notes, URI apk, long size, String digest) {}

    static final class Failure extends IOException {
        Failure(String message) { super(message); }
        Failure(String message, Throwable cause) { super(message, cause); }
    }

    private GitHubUpdates() {}

    static Release check(String installedVersion) throws IOException {
        checkCancelled();
        var connection = connect(LATEST);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        try {
            int response = connection.getResponseCode();
            if (response == 403 || response == 429) throw new Failure("GitHub 暂时限制了检查频率，请稍后重试。");
            if (response != 200) throw new Failure("暂时无法读取 GitHub 发布信息，请稍后重试。");
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream json = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    checkCancelled();
                    if (json.size() + count > MAX_RELEASE_BYTES) throw new Failure("发布信息过大，请稍后重试。");
                    json.write(buffer, 0, count);
                }
                return parseRelease(new JSONObject(new String(json.toByteArray(), StandardCharsets.UTF_8)), installedVersion);
            }
        } catch (JSONException invalid) {
            throw new Failure("GitHub 的发布信息格式有误。", invalid);
        } finally {
            connection.disconnect();
        }
    }

    static Release parseRelease(JSONObject json, String installedVersion) throws IOException, JSONException {
        String tag = json.getString("tag_name");
        if (!tag.startsWith("v") || json.optBoolean("draft") || json.optBoolean("prerelease")) {
            throw new Failure("GitHub 上没有可用的正式版本。");
        }
        String version = tag.substring(1);
        if (compareVersions(version, installedVersion) <= 0) return null;
        String name = "PhotoShare-" + tag + ".apk";
        URI expected = DOWNLOADS.resolve(tag + "/" + name);
        var assets = json.getJSONArray("assets");
        for (int index = 0; index < assets.length(); index++) {
            JSONObject asset = assets.getJSONObject(index);
            if (!name.equals(asset.optString("name")) || !"uploaded".equals(asset.optString("state"))) continue;
            long size = asset.optLong("size");
            String digest = asset.optString("digest");
            if (size <= 0 || size > MAX_APK_BYTES || !DIGEST.matcher(digest).matches()
                    || !expected.toString().equals(asset.optString("browser_download_url"))) {
                throw new Failure("新版 APK 的发布信息不完整。");
            }
            String notes = json.isNull("body") ? "" : json.getString("body").trim();
            return new Release(version, notes, expected, size, digest);
        }
        throw new Failure("新版的安装包尚未上传，请稍后重试。");
    }

    private static int compareVersions(String first, String second) throws IOException {
        if (!VERSION.matcher(first).matches() || !VERSION.matcher(second).matches()) throw new Failure("版本号格式有误。");
        String[] a = first.split("\\.");
        String[] b = second.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int left = i < a.length ? Integer.parseInt(a[i]) : 0;
            int right = i < b.length ? Integer.parseInt(b[i]) : 0;
            if (left != right) return Integer.compare(left, right);
        }
        return 0;
    }

    static File download(Context context, Release release, PackageInfo installed, IntConsumer progress) throws IOException {
        File directory = new File(context.getCacheDir(), "updates");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new Failure("无法创建更新下载目录。");
        File[] expired = directory.listFiles(file -> file.lastModified() < System.currentTimeMillis() - APK_CACHE_AGE);
        if (expired != null) for (File file : expired) file.delete();
        File file = File.createTempFile("PhotoShare-", ".apk", directory);
        boolean success = false;
        try {
            transfer(release, file, progress);
            verifyPackage(context.getPackageManager(), file, installed, release);
            checkCancelled();
            success = true;
            return file;
        } finally {
            if (!success) file.delete();
        }
    }

    private static void transfer(Release release, File file, IntConsumer progress) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new Failure("无法校验下载的安装包。", unavailable);
        }
        var connection = openApk(release.apk());
        try (InputStream input = connection.getInputStream(); var output = new FileOutputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            long downloaded = 0;
            int lastPercent = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkCancelled();
                downloaded += count;
                if (downloaded > release.size()) throw new Failure("APK 大小与发布信息不符。");
                output.write(buffer, 0, count);
                digest.update(buffer, 0, count);
                int percent = (int) (downloaded * 100 / release.size());
                if (percent != lastPercent) progress.accept(percent);
                lastPercent = percent;
            }
            if (downloaded != release.size()) throw new Failure("安装包下载不完整，请重试。");
            StringBuilder actual = new StringBuilder("sha256:");
            for (byte value : digest.digest()) {
                actual.append(Character.forDigit((value & 0xff) >>> 4, 16));
                actual.append(Character.forDigit(value & 0x0f, 16));
            }
            if (!release.digest().equalsIgnoreCase(actual.toString())) throw new Failure("安装包校验失败，请重试。");
        } finally {
            connection.disconnect();
        }
    }

    private static HttpsURLConnection openApk(URI uri) throws IOException {
        for (int hop = 0; hop < 5; hop++) {
            checkCancelled();
            if (!allowedDownload(uri)) throw new Failure("安装包的下载地址不受信任。");
            var connection = connect(uri);
            boolean keep = false;
            try {
                int response = connection.getResponseCode();
                if (response == 200) {
                    keep = true;
                    return connection;
                }
                String location = connection.getHeaderField("Location");
                if (response < 300 || response >= 400 || location == null) {
                    throw new Failure("GitHub 暂时无法下载安装包，请重试。");
                }
                uri = uri.resolve(location);
            } catch (IllegalArgumentException invalid) {
                throw new Failure("安装包的下载地址格式有误。", invalid);
            } finally {
                if (!keep) connection.disconnect();
            }
        }
        throw new Failure("安装包的下载地址跳转次数过多。");
    }

    private static boolean allowedDownload(URI uri) {
        if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null || uri.getPort() != -1) return false;
        String host = uri.getHost();
        return "github.com".equals(host) || "release-assets.githubusercontent.com".equals(host)
                || "objects.githubusercontent.com".equals(host);
    }

    private static HttpsURLConnection connect(URI uri) throws IOException {
        var connection = (HttpsURLConnection) uri.toURL().openConnection();
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(20_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "PhotoShare Android");
        return connection;
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    @SuppressWarnings("deprecation")
    private static void verifyPackage(PackageManager manager, File file, PackageInfo installed, Release release)
            throws IOException {
        PackageInfo downloaded = manager.getPackageArchiveInfo(file.getPath(), signingFlags());
        if (downloaded == null || !installed.packageName.equals(downloaded.packageName)
                || !release.version().equals(downloaded.versionName)
                || versionCode(downloaded) <= versionCode(installed)) {
            throw new Failure("安装包的应用或版本信息不符。");
        }
        Signature[] current = signers(installed);
        Signature[] update = signers(downloaded);
        if (current == null || current.length == 0 || !Arrays.equals(current, update)) {
            throw new Failure("安装包与当前版本的签名不同，无法覆盖安装。");
        }
        if (downloaded.applicationInfo.minSdkVersion > Build.VERSION.SDK_INT) {
            throw new Failure("新版需要更新的 Android 系统。");
        }
    }

    @SuppressWarnings("deprecation")
    static int signingFlags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signers(PackageInfo info) {
        if (Build.VERSION.SDK_INT < 28) return info.signatures;
        return info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
    }

    @SuppressWarnings("deprecation")
    private static long versionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }
}
