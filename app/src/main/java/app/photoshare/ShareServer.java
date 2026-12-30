package app.photoshare;

import static fi.iki.elonen.NanoHTTPD.Response.Status.*;

import fi.iki.elonen.NanoHTTPD;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.FilterOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class ShareServer extends NanoHTTPD {
    static final String SHARE_PATH_PREFIX = "/photoshare/s/";
    interface Assets {
        InputStream open(String path) throws IOException;
    }

    private static final int THUMBNAIL_EDGE = 420;
    private static final int PREVIEW_EDGE = 2048;
    private static final int THUMBNAIL_CACHE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_TRACKED_ARCHIVES = 16;
    private static final String COOKIE = "photo_session";
    private static final String FORM_TYPE = "application/x-www-form-urlencoded";

    private final String host;
    private final String albumName;
    private final String password;
    private final LivePhotos photos;
    private final Consumer<List<Photo>> delivered;
    private final PhotoRatings ratings;
    private final Assets assets;
    private final String sharePath;
    private final String session;
    private final Semaphore decoders = new Semaphore(2);
    private final Semaphore archives = new Semaphore(2);
    private final Map<String, ArchiveProgress> archiveProgress = new LinkedHashMap<>();
    private final Map<String, Integer> attempts = new HashMap<>();
    private long attemptsUntil;
    private int attemptsTotal;
    private final LinkedHashMap<Photo, byte[]> thumbnails = new LinkedHashMap<>(24, .75f, true);
    private int thumbnailBytes;

    ShareServer(String host, String albumName, String password, List<Photo> initial, Assets assets,
                Consumer<List<Photo>> delivered, PhotoRatings ratings) {
        this(host, 0, albumName, password, assets, delivered, ratings, new LivePhotos(),
                SHARE_PATH_PREFIX + Password.token(18) + "/", Password.token(32));
        photos.replace(initial);
    }

    private ShareServer(String host, int port, String albumName, String password, Assets assets,
                        Consumer<List<Photo>> delivered, PhotoRatings ratings, LivePhotos photos,
                        String sharePath, String session) {
        super(host, port);
        this.host = host;
        this.albumName = albumName;
        this.password = password;
        this.photos = photos;
        this.assets = assets;
        this.delivered = delivered;
        this.ratings = ratings;
        this.sharePath = sharePath;
        this.session = session;
        setAsyncRunner(new Connections());
    }

    ShareServer reopen(int port) throws IOException {
        stop();
        ShareServer next = new ShareServer(host, port, albumName, password, assets, delivered, ratings, photos, sharePath, session);
        try {
            next.start(10_000);
            return next;
        } catch (IOException | RuntimeException failure) {
            next.stop();
            throw failure;
        }
    }

    boolean refresh(List<Photo> updated) { return photos.replace(updated); }

    String link() {
        return origin() + sharePath;
    }

    private String origin() {
        return "http://" + host + ":" + getListeningPort();
    }

    @Override protected boolean useGzipWhenAccepted(Response response) {
        return response.getStatus() != NO_CONTENT && super.useGzipWhenAccepted(response);
    }

    @Override
    public Response serve(IHTTPSession request) {
        if (!(host + ":" + getListeningPort()).equals(request.getHeaders().get("host"))) {
            return secure(message(FORBIDDEN, "请使用 App 提供的链接打开相册。"));
        }
        String path = request.getUri();
        if (!path.startsWith(sharePath)) return secure(message(NOT_FOUND, "此相册链接已失效。"));
        try {
            return secure(route(request, path.substring(sharePath.length())));
        } catch (BadRequest | IllegalArgumentException failure) {
            return secure(message(BAD_REQUEST, "请求无效，请刷新页面后重试。"));
        } catch (SecurityException | IOException failure) {
            return secure(message(NOT_FOUND, "无法读取文件，可能已移动或取消授权。"));
        } catch (JSONException failure) {
            return secure(message(INTERNAL_ERROR, "无法读取相册。"));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return secure(message(SERVICE_UNAVAILABLE, "分享已停止。"));
        }
    }

    private Response route(IHTTPSession request, String path)
            throws JSONException, IOException, BadRequest, InterruptedException {
        Method method = request.getMethod();
        boolean post = method == Method.POST;
        if (post && !sameOrigin(request)) return message(FORBIDDEN, "请在相册网页中操作。");
        if (post && path.equals("unlock")) return unlock(request);
        if (method == Method.GET) {
            switch (path) {
                case "": return asset("index.html", "text/html; charset=utf-8");
                case "gallery.css": return asset(path, "text/css; charset=utf-8");
                case "gallery.js", "viewer-gestures.js": return asset(path, "text/javascript; charset=utf-8");
            }
        }
        if (!authorized(request)) return message(UNAUTHORIZED, "请先输入相册密码。");
        if (post && path.equals("download")) return download(request);
        if (post && path.startsWith("rating/")) return ratePhoto(request, photoId(path.substring(7)));
        if (method != Method.GET) return message(METHOD_NOT_ALLOWED, "不支持此操作。");
        if (path.equals("photos")) return listPhotos(request.getParms().get("rev"));
        if (path.equals("ratings")) return listRatings(request.getParms().get("rev"), request.getParms().get("media"));
        String[] parts = path.split("/", -1);
        if (parts.length == 2) {
            if (parts[0].equals("download-status")) return downloadStatus(parts[1]);
            Photo photo = photos.snapshot().photos().get(photoId(parts[1]));
            if (photo == null || !photo.original().published()) return message(NOT_FOUND, "照片已从相册移除。");
            if (parts[0].equals("thumb")) return preview(photo.previewSource(), THUMBNAIL_EDGE);
            if (parts[0].equals("preview")) return preview(photo.previewSource(), PREVIEW_EDGE);
            if (parts[0].equals("original")) return original(photo);
        }
        return message(NOT_FOUND, "找不到此页面。");
    }

    private Response unlock(IHTTPSession request) throws BadRequest, IOException {
        if (password.isEmpty() || authorized(request)) return message(OK, "");
        String supplied = readForm(request, 2048).get("password");
        if (supplied == null || supplied.isEmpty() || supplied.length() > 80) throw new BadRequest();
        if (!allowAttempt(request.getRemoteIpAddress())) {
            Response response = message(TOO_MANY_REQUESTS, "尝试次数过多，请等 30 秒后再试。");
            response.addHeader("Retry-After", "30");
            return response;
        }
        if (!Password.matches(supplied, password)) return message(UNAUTHORIZED, "密码不正确，请重试。");
        Response response = message(OK, "");
        response.addHeader("Set-Cookie", COOKIE + "=" + session + "; Path=" + sharePath + "; HttpOnly; SameSite=Strict");
        return response;
    }

    private synchronized boolean allowAttempt(String address) {
        long now = System.nanoTime();
        if (attemptsUntil == 0 || now - attemptsUntil >= 0) {
            attemptsUntil = now + TimeUnit.SECONDS.toNanos(30);
            attemptsTotal = 0;
            attempts.clear();
        }
        int count = attempts.getOrDefault(address, 0);
        if (count >= 8 || attemptsTotal >= 32) return false;
        attempts.put(address, count + 1);
        attemptsTotal++;
        return true;
    }

    private boolean sameOrigin(IHTTPSession request) {
        String origin = request.getHeaders().get("origin");
        String site = request.getHeaders().get("sec-fetch-site");
        boolean sameSite = "same-origin".equals(site);
        return (site == null || sameSite) && (origin == null || origin.equals(origin())
                || (sameSite && origin.equals("null")));
    }

    private boolean authorized(IHTTPSession request) {
        if (password.isEmpty()) return true;
        String value = request.getCookies().read(COOKIE);
        return value != null && MessageDigest.isEqual(value.getBytes(StandardCharsets.UTF_8),
                session.getBytes(StandardCharsets.UTF_8));
    }

    private Response listPhotos(String knownRevision) throws JSONException {
        LivePhotos.Snapshot snapshot = photos.snapshot();
        if (Integer.toString(snapshot.revision()).equals(knownRevision)) return message(NO_CONTENT, "");
        JSONArray images = new JSONArray();
        Map<String, Integer> fileIds = new HashMap<>();
        for (Map.Entry<Integer, Photo> entry : snapshot.photos().entrySet()) {
            Photo photo = entry.getValue();
            fileIds.put(photo.key(), entry.getKey());
        }
        for (Map.Entry<Integer, Photo> entry : snapshot.photos().entrySet()) {
            Photo photo = entry.getValue();
            JSONObject item = new JSONObject().put("id", entry.getKey()).put("name", photo.name())
                    .put("date", photo.date()).put("size", photo.size()).put("format", photo.format().name());
            if (photo.partner() != null) item.put("partner", fileIds.get(photo.partner().key()));
            if (photo.finished()) item.put("editedFrom", fileIds.get(photo.editedFrom()));
            images.put(item);
        }
        String json = new JSONObject().put("name", albumName).put("revision", snapshot.revision()).put("photos", images).toString();
        return newFixedLengthResponse(OK, "application/json; charset=utf-8", json);
    }

    private Response listRatings(String knownRevision, String knownMedia) throws JSONException {
        LivePhotos.Snapshot media = photos.snapshot();
        PhotoRatings.Snapshot snapshot;
        try {
            snapshot = ratings.snapshot();
        } catch (RuntimeException unavailable) {
            return message(SERVICE_UNAVAILABLE, "暂时无法读取星级。");
        }
        if (Long.toString(snapshot.revision()).equals(knownRevision)
                && Integer.toString(media.revision()).equals(knownMedia)) return message(NO_CONTENT, "");
        JSONObject values = new JSONObject();
        if (!snapshot.values().isEmpty()) {
            for (Map.Entry<Integer, Photo> entry : media.photos().entrySet()) {
                int stars = snapshot.stars(entry.getValue());
                if (stars > 0) values.put(Integer.toString(entry.getKey()), stars);
            }
        }
        JSONObject payload = new JSONObject().put("revision", snapshot.revision())
                .put("media", media.revision()).put("ratings", values);
        return newFixedLengthResponse(OK, "application/json; charset=utf-8", payload.toString());
    }

    private Response ratePhoto(IHTTPSession request, int id) throws IOException, BadRequest {
        Map<String, String> fields = readForm(request, 128);
        String value = fields.get("stars");
        if (value == null || !value.matches("[0-5]")) throw new BadRequest();
        LivePhotos.Snapshot media = photos.snapshot();
        Photo photo = media.photos().get(id);
        if (photo == null) return message(NOT_FOUND, "照片已从相册移除。");
        if (!Long.toString(photo.date()).equals(fields.get("date"))
                || !Long.toString(photo.size()).equals(fields.get("size"))) {
            return message(CONFLICT, "照片已更新，请返回相册刷新后再评分。");
        }
        // A finished JPEG shares the rating of its original and the paired RAW.
        if (photo.finished()) {
            if (!photo.original().published()) return message(CONFLICT, "成片已更新，请刷新相册。");
            String original = photo.editedFrom();
            photo = media.photos().values().stream().filter(p -> p.key().equals(original)).findFirst().orElse(null);
            if (photo == null) return message(NOT_FOUND, "原片已移除。");
        }
        int stars = Integer.parseInt(value);
        try {
            ratings.set(photo, stars);
        } catch (RuntimeException unavailable) {
            return message(SERVICE_UNAVAILABLE, "暂时无法保存星级，请重试。");
        }
        return message(NO_CONTENT, "");
    }

    private Response asset(String filename, String type) throws IOException {
        return newChunkedResponse(OK, type, assets.open("web/" + filename));
    }

    private Response preview(Photo photo, int edge) throws InterruptedException {
        byte[] bytes = edge == THUMBNAIL_EDGE ? cached(photo) : null;
        if (bytes == null) {
            decoders.acquire();
            try {
                bytes = edge == THUMBNAIL_EDGE ? cached(photo) : null;
                if (bytes == null) {
                    bytes = photo.preview().render(edge);
                    if (edge == THUMBNAIL_EDGE) cache(photo, bytes);
                }
            } catch (IOException | RuntimeException failure) {
                return message(UNSUPPORTED_MEDIA_TYPE, "此照片无法预览，可以下载原图。");
            } finally {
                decoders.release();
            }
        }
        String mime = (bytes[0] & 0xff) == 0x89 ? "image/png" : "image/jpeg";
        return newFixedLengthResponse(OK, mime, new ByteArrayInputStream(bytes), bytes.length);
    }

    private synchronized byte[] cached(Photo photo) {
        return thumbnails.get(photo);
    }

    private synchronized void cache(Photo photo, byte[] bytes) {
        if (bytes.length > THUMBNAIL_CACHE_BYTES) return;
        byte[] previous = thumbnails.put(photo, bytes);
        thumbnailBytes += bytes.length - (previous == null ? 0 : previous.length);
        var oldest = thumbnails.values().iterator();
        while (thumbnailBytes > THUMBNAIL_CACHE_BYTES && oldest.hasNext()) {
            thumbnailBytes -= oldest.next().length;
            oldest.remove();
        }
    }

    private Response original(Photo photo) throws IOException {
        Response response = new DeliveryResponse("application/octet-stream", photo.original().open(),
                photo.size(), complete -> {
                    if (complete) delivered.accept(java.util.Collections.singletonList(photo));
                });
        attachment(response, "photo", safeName(photo.finished() ? "成片_" + photo.name() : photo.name(), "photo"));
        return response;
    }

    private Response download(IHTTPSession request) throws IOException, BadRequest {
        Map<String, String> form = readForm(request, 256 * 1024);
        String requestId = form.get("requestId");
        if (requestId != null && !validDownloadId(requestId)) throw new BadRequest();
        LivePhotos.Snapshot snapshot = photos.snapshot();
        List<Photo> selected;
        if ("1".equals(form.get("all"))) {
            if (!Integer.toString(snapshot.revision()).equals(form.get("revision"))) {
                return message(CONFLICT, "相册照片已更新，请确认清单后重试。");
            }
            selected = new ArrayList<>(snapshot.photos().values());
        } else {
            String ids = form.get("photoIds");
            if (ids == null || ids.isEmpty()) return message(BAD_REQUEST, "请先选择要下载的照片。");
            Set<Integer> unique = new LinkedHashSet<>();
            for (String id : ids.split(",", -1)) unique.add(photoId(id));
            selected = new ArrayList<>(unique.size());
            for (int id : unique) {
                Photo photo = snapshot.photos().get(id);
                if (photo == null) return message(CONFLICT, "清单中有照片已被移除，请更新后重新下载。");
                selected.add(photo);
            }
        }
        if (selected.isEmpty()) return message(BAD_REQUEST, "相册里没有可下载的照片。");
        for (Photo photo : selected) {
            if (!photo.original().published()) return message(CONFLICT, "清单中的成片已撤回或更新，请刷新后重试。");
        }
        if (!archives.tryAcquire()) return message(TOO_MANY_REQUESTS, "正在打包其他下载，请稍后重试。");
        ArchiveProgress progress = new ArchiveProgress(selected.size());
        if (requestId != null && !trackArchive(requestId, progress)) {
            archives.release();
            return message(CONFLICT, "下载请求已存在或下载繁忙，请稍后重试。");
        }
        ArchiveInput stream;
        try {
            stream = new ArchiveInput(selected, archives, progress);
        } catch (IOException | RuntimeException failure) {
            progress.finish(false);
            archives.release();
            throw failure;
        }
        Response response = new DeliveryResponse("application/zip", stream, -1, complete -> {
            progress.finish(complete);
            if (complete) delivered.accept(selected);
        });
        attachment(response, "album.zip", safeName(albumName, "album") + ".zip");
        return response;
    }

    private static boolean validDownloadId(String value) {
        return value.matches("[0-9a-f]{32}");
    }

    private synchronized boolean trackArchive(String id, ArchiveProgress progress) {
        if (archiveProgress.containsKey(id)) return false;
        if (archiveProgress.size() >= MAX_TRACKED_ARCHIVES) {
            var entries = archiveProgress.values().iterator();
            while (entries.hasNext()) {
                if (entries.next().finished()) {
                    entries.remove();
                    break;
                }
            }
            if (archiveProgress.size() >= MAX_TRACKED_ARCHIVES) return false;
        }
        archiveProgress.put(id, progress);
        return true;
    }

    private synchronized Response downloadStatus(String id) throws JSONException, BadRequest {
        if (!validDownloadId(id)) throw new BadRequest();
        ArchiveProgress progress = archiveProgress.get(id);
        if (progress == null) return message(NOT_FOUND, "尚未找到下载进度。");
        return newFixedLengthResponse(OK, "application/json; charset=utf-8", progress.json().toString());
    }

    private static int photoId(String value) throws BadRequest {
        if (!value.matches("[0-9]{1,9}")) throw new BadRequest();
        return Integer.parseInt(value);
    }

    private static Map<String, String> readForm(IHTTPSession request, int limit) throws IOException, BadRequest {
        Map<String, String> headers = request.getHeaders();
        String type = headers.getOrDefault("content-type", "").split(";", 2)[0].trim();
        String length = headers.getOrDefault("content-length", "");
        if (!FORM_TYPE.equalsIgnoreCase(type) || headers.containsKey("transfer-encoding")
                || !length.matches("[0-9]{1,7}")) throw new BadRequest();
        int count = Integer.parseInt(length);
        if (count <= 0 || count > limit) throw new BadRequest();
        byte[] body = new byte[count];
        InputStream input = request.getInputStream();
        int read = 0;
        while (read < count) {
            int received = input.read(body, read, count - read);
            if (received < 0) throw new BadRequest();
            read += received;
        }
        Map<String, String> fields = new HashMap<>();
        for (String pair : new String(body, StandardCharsets.UTF_8).split("&")) {
            String[] entry = pair.split("=", 2);
            if (entry.length != 2) throw new BadRequest();
            fields.put(URLDecoder.decode(entry[0], "UTF-8"), URLDecoder.decode(entry[1], "UTF-8"));
        }
        return fields;
    }

    private static Response message(Response.Status status, String body) {
        return newFixedLengthResponse(status, "text/plain; charset=utf-8", body);
    }

    private static Response secure(Response response) {
        response.closeConnection(true);
        response.addHeader("Cache-Control", "no-store");
        response.addHeader("X-Content-Type-Options", "nosniff");
        response.addHeader("Referrer-Policy", "same-origin");
        response.addHeader("Content-Security-Policy", "default-src 'self'; object-src 'none'; base-uri 'none'; "
                + "frame-ancestors 'self'; frame-src 'self'; form-action 'self'");
        return response;
    }

    private static String safeName(String name, String fallback) {
        String safe = name.replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]", "_")
                .replaceAll("^[ .]+|[ .]+$", "");
        if (safe.isEmpty()) return fallback;
        String stem = safe.split("\\.", 2)[0].replaceAll(" +$", "");
        if (stem.matches("(?i)CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) return "_" + safe;
        return safe;
    }

    private static void attachment(Response response, String fallback, String filename) {
        StringBuilder encoded = new StringBuilder();
        for (byte value : filename.getBytes(StandardCharsets.UTF_8)) {
            int code = value & 0xff;
            encoded.append('%').append(Character.forDigit(code >> 4, 16)).append(Character.forDigit(code & 15, 16));
        }
        response.addHeader("Content-Disposition", "attachment; filename=\"" + fallback + "\"; filename*=UTF-8''" + encoded);
    }

    private static final class BadRequest extends Exception {}

    private static final class DeliveryResponse extends Response {
        private final DownloadInput input;
        private final Consumer<Boolean> onFinished;

        DeliveryResponse(String contentType, InputStream input, long expected, Consumer<Boolean> onFinished) {
            this(contentType, new DownloadInput(input, expected), onFinished);
        }

        private DeliveryResponse(String contentType, DownloadInput input, Consumer<Boolean> onFinished) {
            super(OK, contentType, input, -1);
            this.input = input;
            this.onFinished = onFinished;
        }

        @Override protected void send(OutputStream outputStream) {
            DownloadOutput output = new DownloadOutput(outputStream);
            boolean complete = false;
            try {
                super.send(output);
                complete = input.complete && !output.failed;
            } finally {
                onFinished.accept(complete);
            }
        }
    }

    private static final class DownloadInput extends FilterInputStream {
        private final long expected;
        private long bytes;
        private boolean complete;

        DownloadInput(InputStream stream, long expected) {
            super(stream);
            this.expected = expected;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = in.read(buffer, offset, length);
            if (count > 0) bytes += count;
            if (count == -1) {
                if (expected > 0 && bytes != expected) throw new IOException("Photo changed during download");
                complete = true;
            }
            return count;
        }
    }

    private static final class DownloadOutput extends FilterOutputStream {
        private boolean failed;

        DownloadOutput(OutputStream output) { super(output); }

        @Override public void write(int value) throws IOException {
            try { out.write(value); }
            catch (IOException problem) { failed = true; throw problem; }
        }

        @Override public void write(byte[] buffer, int offset, int length) throws IOException {
            try { out.write(buffer, offset, length); }
            catch (IOException problem) { failed = true; throw problem; }
        }

        @Override public void flush() throws IOException {
            try { out.flush(); }
            catch (IOException problem) { failed = true; throw problem; }
        }
    }

    private static final class Connections implements AsyncRunner {
        private final Set<ClientHandler> clients = new HashSet<>();
        private final ThreadPoolExecutor threads = new ThreadPoolExecutor(0, 18, 30, TimeUnit.SECONDS,
                new SynchronousQueue<>());

        @Override public synchronized void exec(ClientHandler client) {
            clients.add(client);
            try {
                threads.execute(client);
            } catch (RejectedExecutionException busy) {
                clients.remove(client);
                client.close();
            }
        }

        @Override public synchronized void closed(ClientHandler client) {
            clients.remove(client);
        }

        @Override public synchronized void closeAll() {
            threads.shutdownNow();
            for (ClientHandler client : clients) client.close();
        }
    }

    private static final class ArchiveInput extends PipedInputStream {
        private volatile IOException failure;

        ArchiveInput(List<Photo> photos, Semaphore archives, ArchiveProgress progress) throws IOException {
            super(64 * 1024);
            PipedOutputStream sink = new PipedOutputStream(this);
            Thread producer = new Thread(() -> writeArchive(photos, archives, progress, sink), "PhotoShare ZIP");
            producer.setDaemon(true);
            producer.start();
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = super.read(bytes, offset, length);
            if (count < 0 && failure != null) throw failure;
            return count;
        }

        private void writeArchive(List<Photo> photos, Semaphore archives, ArchiveProgress progress,
                                  PipedOutputStream sink) {
            try (PipedOutputStream output = sink;
                 ZipOutputStream zip = new ZipOutputStream(new FilterOutputStream(output) {
                     @Override public void write(byte[] data, int offset, int length) throws IOException {
                         if (failure != null) throw failure;
                         out.write(data, offset, length);
                     }
                     @Override public void write(int value) throws IOException {
                         if (failure != null) throw failure;
                         out.write(value);
                     }
                 })) {
                zip.setLevel(Deflater.NO_COMPRESSION);
                try {
                    Set<String> names = new HashSet<>();

                    Set<String> finishedNames = new HashSet<>();
                    boolean hasResults = photos.stream().anyMatch(Photo::finished);
                    byte[] buffer = new byte[64 * 1024];
                    for (Photo photo : photos) {
                        try (InputStream image = photo.original().open()) {
                            String folder = photo.finished() ? "成片/" : hasResults ? "原片/" : "";
                            String name = uniqueName(photo.name(), photo.finished() ? finishedNames : names);
                            ZipEntry entry = new ZipEntry(folder + name);
                            if (photo.date() > 0) entry.setTime(photo.date());
                            zip.putNextEntry(entry);
                            int count;
                            while ((count = image.read(buffer)) != -1) {
                                zip.write(buffer, 0, count);
                                progress.bytes += count;
                            }
                            zip.closeEntry();
                        }
                        progress.packed++;
                    }
                } catch (IOException | RuntimeException problem) {
                    failure = new IOException("无法完成相册下载", problem);
                }
            } catch (IOException problem) {
                if (failure == null) failure = problem;
            } finally {
                archives.release();
            }
        }

        private static String uniqueName(String filename, Set<String> names) {
            String safe = safeName(filename, "photo");
            if (names.add(safe.toLowerCase(Locale.ROOT))) return safe;
            int dot = safe.lastIndexOf('.');
            String stem = dot > 0 ? safe.substring(0, dot) : safe;
            String extension = dot > 0 ? safe.substring(dot) : "";
            int counter = 2;
            while (true) {
                String candidate = stem + " (" + counter++ + ")" + extension;
                if (names.add(candidate.toLowerCase(Locale.ROOT))) return candidate;
            }
        }
    }

    private static final class ArchiveProgress {
        private final int total;
        private volatile int packed;
        private volatile long bytes;
        private volatile String state = "streaming";

        ArchiveProgress(int total) { this.total = total; }

        void finish(boolean complete) { state = complete ? "sent" : "failed"; }

        boolean finished() { return !state.equals("streaming"); }

        JSONObject json() throws JSONException {
            return new JSONObject().put("state", state).put("total", total)
                    .put("packed", packed).put("bytes", bytes);
        }
    }
}
