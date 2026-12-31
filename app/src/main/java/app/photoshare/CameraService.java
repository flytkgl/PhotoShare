package app.photoshare;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.net.BindException;
import java.net.Inet4Address;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CameraService extends Service {
    private static final String STOP = "app.photoshare.STOP_CAMERA";
    private static final String ALBUM_CHANGED = "app.photoshare.CAMERA_ALBUM_CHANGED";
    private static final String CHANNEL = "camera_receive";
    private static final int NOTIFICATION = 2;
    private static final String FOLDER_UNAVAILABLE = "文件夹不可写。请编辑相册并重新选择可写的本机文件夹。";

    record State(String album, String pendingAlbum, String host, int port, int connected, int received,
                 String last, String errorAlbum, String error) {
        boolean active() { return album != null; }
    }

    private static final State IDLE = new State(null, null, null, 0, 0, 0, null, null, null);
    private static State state = IDLE;
    private static final Set<Runnable> listeners = new HashSet<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LanNetwork.Outage outage = new LanNetwork.Outage();
    private CameraFtp ftp;
    private LanKeepAwake keepAwake;
    private FtpDestination<AlbumStore.Album> destination;
    private boolean destroyed;
    private boolean stopping;
    private String host;
    private int port;
    private int connected;
    private int listenerVersion;
    private int switchRequest;
    private String errorAlbum;
    private String error;
    private String notificationAlbum;

    static State state() { return state; }
    static void observe(Runnable listener) { listeners.add(listener); }
    static void unobserve(Runnable listener) { listeners.remove(listener); }

    static void start(Context context, String albumId) {
        Intent intent = new Intent(context, CameraService.class).putExtra("album", albumId);
        if (state.active()) context.startService(intent);
        else context.startForegroundService(intent);
    }

    static void stop(Context context) { context.stopService(new Intent(context, CameraService.class)); }

    static void albumChanged(Context context, String albumId) {
        if (state.active()) context.startService(new Intent(context, CameraService.class).setAction(ALBUM_CHANGED)
                .putExtra("album", albumId));
    }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "相机 FTP 收图", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || STOP.equals(intent.getAction())) {
            endService();
            return START_NOT_STICKY;
        }
        String key = intent.getStringExtra("album");
        if (ALBUM_CHANGED.equals(intent.getAction())) {
            if (destination == null) stopSelf(id);
            else invalidateAlbum(key);
            return START_NOT_STICKY;
        }
        if (stopping) return START_NOT_STICKY;
        AlbumStore.Album album = new AlbumStore(this).find(key);
        if (destination != null) {
            if (album != null) requestSwitch(album);
            return START_NOT_STICKY;
        }

        startForeground(NOTIFICATION, notification("正在启动 FTP 收图…", key));
        CameraProfile profile = CameraProfile.load(this);
        if (album == null || profile == null) {
            fail(key, "请先保存相机连接设置。");
            return START_NOT_STICKY;
        }
        FtpDestination<AlbumStore.Album> target = new FtpDestination<>(album);
        destination = target;
        port = profile.port();
        publishState();
        worker.execute(() -> open(album, profile, target));
        return START_NOT_STICKY;
    }

    private void open(AlbumStore.Album album, CameraProfile profile, FtpDestination<AlbumStore.Album> target) {
        try {
            if (!AlbumMedia.canCreate(getContentResolver(), album.folder())) {
                main.post(() -> fail(album.id(), FOLDER_UNAVAILABLE));
                return;
            }
            Inet4Address address = LanNetwork.address(this);
            if (address == null) {
                main.post(() -> fail(album.id(), "请先让手机连接 Wi-Fi 或开启个人热点。"));
                return;
            }
            CameraFtp running = listen(address, profile, target, 0);
            main.post(() -> {
                if (destroyed || stopping) { running.close(); return; }
                ftp = running;
                keepAwake = new LanKeepAwake(this, address, "FTP");
                host = address.getHostAddress();
                port = running.port();
                publishState();
                watch(address, profile);
            });
        } catch (BindException busy) {
            main.post(() -> fail(album.id(), "FTP 端口无法使用。请在相机设置里换一个端口。"));
        } catch (IOException | RuntimeException failure) {
            main.post(() -> fail(album.id(), "无法开启 FTP 收图。请检查局域网和文件夹权限。"));
        }
    }

    private CameraFtp listen(Inet4Address address, CameraProfile profile, FtpDestination<AlbumStore.Album> target,
                             int version) throws IOException {
        return new CameraFtp(address, profile.port(), profile.username(), profile.password(),
                () -> beginUpload(target), delta -> main.post(() -> {
                    if (version != listenerVersion) return;
                    connected = Math.max(0, connected + delta);
                    publishState();
                }));
    }

    private CameraFtp.Upload beginUpload(FtpDestination<AlbumStore.Album> target) throws IOException {
        AlbumStore.Album album = target.beginUpload();
        return new CameraFtp.Upload() {
            private String saved;

            @Override public void save(String filename, InputStream input, long expectedBytes) throws IOException {
                AlbumMedia.Upload upload=AlbumMedia.receive(getContentResolver(),album.folder(),filename,input,expectedBytes);
                saved=upload.name();
                // A render failure must never turn an already published FTP upload into a 451 retry.
                try{
                    AutoEdit.received(CameraService.this,album,upload);
                }catch(Exception | OutOfMemoryError error){
                    Log.w("CameraService","Auto edit unavailable",error);
                    main.post(()->android.widget.Toast.makeText(CameraService.this,
                            "原片已保存，自动修图未启动，请到选片页检查",android.widget.Toast.LENGTH_LONG).show());
                }
            }

            @Override public void close() {
                target.finishUpload(saved);
                if (saved != null) AlbumSignals.folderChanged(album.folder());
                main.post(CameraService.this::publishState);
            }
        };
    }

    private void requestSwitch(AlbumStore.Album album) {
        if (destination.status().current().id().equals(album.id())) return;
        int request = ++switchRequest;
        errorAlbum = null;
        error = null;
        destination.request(album);
        publishState();
        worker.execute(() -> {
            boolean writable;
            try { writable = AlbumMedia.canCreate(getContentResolver(), album.folder()); }
            catch (RuntimeException unavailable) { writable = false; }
            boolean valid = writable;
            main.post(() -> {
                if (destroyed || stopping || request != switchRequest) return;
                if (valid && album.equals(new AlbumStore(this).find(album.id()))) {
                    destination.approve();
                } else {
                    destination.cancel();
                    errorAlbum = album.id();
                    error = FOLDER_UNAVAILABLE;
                }
                publishState();
            });
        });
    }

    private void invalidateAlbum(String id) {
        if (stopping) return;
        switch (destination.invalidate(album -> album.id().equals(id))) {
            case CURRENT -> endService();
            case PENDING -> {
                switchRequest++;
                publishState();
            }
            case NONE -> { }
        }
    }

    private void watch(Inet4Address address, CameraProfile profile) {
        main.postDelayed(() -> {
            if (destroyed || stopping || ftp == null) return;
            boolean available = LanNetwork.staysAvailable(address);
            if (available && outage.needsRecovery()) reopen(address, profile);
            else finishNetworkCheck(address, profile, available);
        }, 4000);
    }

    private void reopen(Inet4Address address, CameraProfile profile) {
        CameraFtp previous = ftp;
        FtpDestination<AlbumStore.Album> target = destination;
        int version = ++listenerVersion;
        connected = 0;
        worker.execute(() -> {
            previous.close();
            CameraFtp restored = null;
            try { restored = listen(address, profile, target, version); }
            catch (IOException | RuntimeException failure) {
                Log.w("PhotoShare", "Could not reopen the FTP listener", failure);
            }
            CameraFtp replacement = restored;
            main.post(() -> {
                if (destroyed || stopping) {
                    if (replacement != null) replacement.close();
                    return;
                }
                if (replacement != null) ftp = replacement;
                publishState();
                finishNetworkCheck(address, profile, replacement != null);
            });
        });
    }

    private void finishNetworkCheck(Inet4Address address, CameraProfile profile, boolean available) {
        if (outage.hasExpired(available)) {
            fail(destination.status().current().id(), "局域网连接已断开，请联网后重新启动 FTP。");
        } else watch(address, profile);
    }

    private void publishState() {
        if (destroyed || stopping || destination == null) return;
        var status = destination.status();
        AlbumStore.Album album = status.current();
        String pending = status.pending() == null ? null : status.pending().id();
        publish(new State(album.id(), pending, host, port, connected, status.received(), status.last(), errorAlbum, error));
        if (host != null && !album.id().equals(notificationAlbum)) {
            notificationAlbum = album.id();
            getSystemService(NotificationManager.class).notify(NOTIFICATION,
                    notification("「" + album.name() + "」正在等待或接收相机照片", album.id()));
        }
    }

    private Notification notification(String message, String album) {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Intent activity = new Intent(this, MainActivity.class).putExtra("openAlbum", album)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(this, 3, activity, flags);
        PendingIntent stop = PendingIntent.getService(this, 4, new Intent(this, CameraService.class).setAction(STOP), flags);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_share_notification)
                .setContentTitle("相机 FTP 收图").setContentText(message).setContentIntent(open)
                .setOngoing(true).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "停止收图", stop).build()).build();
    }

    private void fail(String album, String message) {
        if (destroyed || stopping) return;
        publish(new State(null, null, null, 0, 0, 0, null, album, message));
        endService();
    }

    private void endService() {
        stopping = true;
        if (destination != null) destination.close();
        stopSelf();
    }

    private static void publish(State next) {
        state = next;
        for (Runnable listener : listeners) listener.run();
    }

    @Override public void onDestroy() {
        destroyed = true;
        if (keepAwake != null) keepAwake.close();
        if (destination != null) destination.close();
        worker.shutdownNow();
        if (ftp != null) ftp.close();
        if (state.active()) publish(IDLE);
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
