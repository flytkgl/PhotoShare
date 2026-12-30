package app.photoshare;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

final class AlbumSignals {
    record Change(Uri folder, String deliveredAlbum, String ratedAlbum,String editingAlbum) {}

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Set<Consumer<Change>> listeners = new HashSet<>();

    private AlbumSignals() {}

    static void observe(Consumer<Change> listener) { listeners.add(listener); }

    static void unobserve(Consumer<Change> listener) { listeners.remove(listener); }

    static void folderChanged(Uri folder) { emit(new Change(AlbumMedia.folderIdentity(folder), null, null,null)); }

    static void delivered(String album) { emit(new Change(null, album, null,null)); }

    static void rated(String album) { emit(new Change(null, null, album,null)); }

    static void editing(String album){emit(new Change(null,null,null,album));}

    private static void emit(Change change) {
        MAIN.post(() -> {
            for (Consumer<Change> listener : new ArrayList<>(listeners)) listener.accept(change);
        });
    }
}
