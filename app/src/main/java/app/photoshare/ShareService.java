package app.photoshare;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class ShareService extends Service {
    private static final String START = "app.photoshare.START";
    private static final String STOP = "app.photoshare.STOP";
    private static final String STOP_ALL = "app.photoshare.STOP_ALL";
    private static final String EXTRA_ALBUM = "album";
    private static final String CHANNEL = "lan_sharing";
    private static final int NOTIFICATION = 1;
    private static final int NETWORK_CHECK_INTERVAL = 4000;

    record State(String name, String url, int count, String error) {
        boolean starting() { return name != null && url == null; }
        boolean active() { return name != null; }
    }

    // Service commands, published state, and UI observers all run on the main thread.
    private static final State IDLE = new State(null, null, 0, null);
    private static final Map<String, State> states = new LinkedHashMap<>();
    private static final Set<Runnable> listeners = new HashSet<>();
    private static boolean keepScreenOn;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private LanKeepAwake keepAwake;
    private int lastStartId;

    private final Consumer<AlbumSignals.Change> folderChanged = change -> {
        for (Session session : sessions.values()) {
            if (session.folder.equals(change.folder())) session.refresh();
        }
    };

    static State state(String albumId) { return states.getOrDefault(albumId, IDLE); }

    static boolean keepScreenOn() { return keepScreenOn; }

    static void setKeepScreenOn(boolean enabled) {
        boolean next = enabled && states.values().stream().anyMatch(state -> state.url() != null);
        if (keepScreenOn != next) {
            keepScreenOn = next;
            notifyObservers();
        }
    }

    static void observe(Runnable listener) { listeners.add(listener); }

    static void unobserve(Runnable listener) { listeners.remove(listener); }

    static void start(Context context, String albumId) {
        Intent intent = new Intent(context, ShareService.class).setAction(START).putExtra(EXTRA_ALBUM, albumId);
        context.startForegroundService(intent);
    }

    static void stop(Context context, String albumId) {
        if (state(albumId).active()) {
            context.startService(new Intent(context, ShareService.class).setAction(STOP).putExtra(EXTRA_ALBUM, albumId));
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationChannel channel = new NotificationChannel(CHANNEL, "局域网相册分享", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        AlbumSignals.observe(folderChanged);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        String action = intent == null ? STOP_ALL : intent.getAction();
        if (STOP_ALL.equals(action)) {
            closeSessions();
            sessionsChanged();
        } else if (STOP.equals(action)) {
            Session session = sessions.get(intent.getStringExtra(EXTRA_ALBUM));
            if (session != null) finish(session, null);
            else if (sessions.isEmpty()) stopSelfResult(lastStartId);
        } else if (START.equals(action)) {
            String albumId = intent.getStringExtra(EXTRA_ALBUM);
            Session existing = sessions.get(albumId);
            AlbumStore.Album album = new AlbumStore(this).find(albumId);
            if (existing != null) {
                startForeground(NOTIFICATION, notification());
            } else if (album != null) {
                Session session = new Session(album);
                sessions.put(albumId, session);
                states.put(albumId, new State(album.name(), null, 0, null));
                startForeground(NOTIFICATION, notification());
                notifyObservers();
                worker.execute(session::open);
            } else {
                startForeground(NOTIFICATION, notification());
                if (albumId != null) states.put(albumId, new State(null, null, 0, "这个相册已被移除。"));
                sessionsChanged();
            }
        }
        return START_NOT_STICKY;
    }

    private void recordDelivery(String album, List<Photo> photos) {
        try { DeliveryStore.get(this).record(album, photos); }
        catch (RuntimeException failure) { Log.w("PhotoShare", "Could not record the completed download", failure); }
    }

    private Notification notification() {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 1, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, ShareService.class).setAction(STOP_ALL), flags);
        String description = "正在启动分享…";
        if (sessions.size() == 1) {
            Session session = sessions.values().iterator().next();
            String activity = session.server == null ? "正在准备分享" : "正在分享";
            description = activity + "「" + session.album.name() + "」";
        } else if (sessions.size() > 1) {
            description = sessions.size() + " 个相册正在分享";
        }
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_share_notification)
                .setContentTitle("近享相册")
                .setContentText(description)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, sessions.size() > 1 ? "停止全部分享" : "停止分享", stop).build())
                .build();
    }

    private void finish(Session session, String error) {
        if (session.closed) return;
        String albumId = session.album.id();
        session.close();
        sessions.remove(albumId);
        if (error == null) states.remove(albumId);
        else states.put(albumId, new State(null, null, 0, error));
        sessionsChanged();
    }

    private void sessionsChanged() {
        if (sessions.isEmpty()) {
            releaseKeepAwake();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelfResult(lastStartId);
        } else {
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
        }
        notifyObservers();
    }

    private static void notifyObservers() {
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
    }

    private void closeSessions() {
        for (Session session : sessions.values()) {
            session.close();
            states.remove(session.album.id());
        }
        sessions.clear();
    }

    private void releaseKeepAwake() {
        keepScreenOn = false;
        if (keepAwake != null) {
            keepAwake.close();
            keepAwake = null;
        }
    }

    @Override public void onDestroy() {
        AlbumSignals.unobserve(folderChanged);
        closeSessions();
        releaseKeepAwake();
        worker.shutdownNow();
        stopForeground(STOP_FOREGROUND_REMOVE);
        notifyObservers();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private final class Session {
        final AlbumStore.Album album;
        final Uri folder;
        final LanNetwork.Outage outage = new LanNetwork.Outage();
        final Runnable networkCheck = this::watchNetwork;
        volatile boolean closed;
        ShareServer server;
        Inet4Address address;
        int port;
        int refreshTicks;
        boolean refreshing;
        boolean refreshRequested;

        Session(AlbumStore.Album album) {
            this.album = album;
            folder = AlbumMedia.folderIdentity(album.folder());
        }

        void open() {
            if (closed) return;
            ShareServer candidate = null;
            try {
                Inet4Address bindAddress = LanNetwork.address(ShareService.this);
                if (bindAddress == null) {
                    fail("未找到局域网地址。连接 Wi-Fi 或开启热点后再试。");
                    return;
                }
                List<Photo> photos;
                try {
                    photos = AlbumMedia.scan(getContentResolver(), album.folder());
                } catch (IOException | RuntimeException inaccessible) {
                    fail("无法读取文件夹。请编辑相册并重新选择文件夹。");
                    return;
                }
                if (closed) return;
                candidate = new ShareServer(bindAddress.getHostAddress(), album.name(), album.password(),
                        photos, getAssets()::open, delivered -> recordDelivery(album.id(), delivered),
                        RatingStore.get(ShareService.this).forAlbum(album.id()));
                candidate.start(10_000);
                ShareServer opened = candidate;
                int count = Photo.captureCount(photos);
                main.post(() -> {
                    if (closed) {
                        opened.stop();
                        return;
                    }
                    server = opened;
                    address = bindAddress;
                    port = opened.getListeningPort();
                    if (keepAwake == null) keepAwake = new LanKeepAwake(ShareService.this, address, "Share");
                    states.put(album.id(), new State(album.name(), opened.link(), count, null));
                    sessionsChanged();
                    refresh();
                    main.postDelayed(networkCheck, NETWORK_CHECK_INTERVAL);
                });
            } catch (IOException | RuntimeException failure) {
                if (candidate != null) candidate.stop();
                fail("开启局域网服务失败，请检查网络后重试。");
            }
        }

        void refresh() {
            ShareServer running = server;
            if (closed || running == null) return;
            if (refreshing) {
                refreshRequested = true;
                return;
            }
            refreshing = true;
            worker.execute(() -> {
                if (closed) return;
                try {
                    List<Photo> updated = AlbumMedia.scan(getContentResolver(), album.folder());
                    boolean changed = running.refresh(updated);
                    int count = changed ? Photo.captureCount(updated) : 0;
                    main.post(() -> {
                        if (closed) return;
                        refreshing = false;
                        if (changed) {
                            State before = state(album.id());
                            states.put(album.id(), new State(before.name(), before.url(), count, null));
                            notifyObservers();
                        }
                        if (refreshRequested) {
                            refreshRequested = false;
                            refresh();
                        }
                    });
                } catch (IOException | RuntimeException inaccessible) {
                    fail("相册文件夹已不可用，分享已停止。");
                }
            });
        }

        void watchNetwork() {
            if (closed) return;
            ShareServer previous = server;
            boolean recover = outage.needsRecovery();
            worker.execute(() -> {
                if (closed) return;
                boolean connected = LanNetwork.staysAvailable(address);
                ShareServer restored = null;
                if (connected && recover && !closed) {
                    try { restored = previous.reopen(port); }
                    catch (IOException | RuntimeException failure) {
                        connected = false;
                        Log.w("PhotoShare", "Could not reopen the share listener", failure);
                    }
                }
                boolean available = connected;
                ShareServer replacement = restored;
                main.post(() -> {
                    if (closed) {
                        if (replacement != null) replacement.stop();
                        return;
                    }
                    if (replacement != null) server = replacement;
                    if (outage.hasExpired(available)) {
                        finish(this, "局域网连接已断开，分享已停止。请联网后重新开启分享。");
                        return;
                    }
                    if (replacement != null || (available && ++refreshTicks % 3 == 0)) refresh();
                    main.postDelayed(networkCheck, NETWORK_CHECK_INTERVAL);
                });
            });
        }

        void fail(String message) { main.post(() -> finish(this, message)); }

        void close() {
            closed = true;
            main.removeCallbacks(networkCheck);
            if (server != null) server.stop();
        }
    }
}
