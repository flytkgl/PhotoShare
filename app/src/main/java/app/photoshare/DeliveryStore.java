package app.photoshare;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class DeliveryStore extends SQLiteOpenHelper {
    private static final String FINISHED = "成片 · ";

    record Item(String name, String format, int downloads, long lastSent, Photo photo) {}
    record Group(String key, String title, long lastSent, List<Item> files) {
        Photo cover() {
            for (Item item : files) if (item.photo() != null) return item.photo();
            return null;
        }
    }

    private static DeliveryStore instance;

    private DeliveryStore(Context context) { super(context, "deliveries.db", null, 2); }

    static synchronized DeliveryStore get(Context context) {
        if (instance == null) instance = new DeliveryStore(context.getApplicationContext());
        return instance;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE delivery (album TEXT NOT NULL, photo TEXT NOT NULL, name TEXT NOT NULL, "
                + "downloads INTEGER NOT NULL, last_sent INTEGER NOT NULL, capture TEXT, PRIMARY KEY(album, photo))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE delivery ADD COLUMN capture TEXT");
    }

    void record(String album, List<Photo> photos) {
        long now = System.currentTimeMillis();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Photo photo : photos) {
                ContentValues item = new ContentValues();
                item.put("album", album);
                item.put("photo", photo.key());
                String name = photo.finished() ? FINISHED + photo.name() : photo.name();
                item.put("name", name);
                item.put("downloads", 0);
                item.put("last_sent", now);
                db.insertWithOnConflict("delivery", null, item, SQLiteDatabase.CONFLICT_IGNORE);
                db.execSQL("UPDATE delivery SET downloads=downloads+1, last_sent=?, name=?, capture=? WHERE album=? AND photo=?",
                        new Object[]{now, name, captureKey(photo), album, photo.key()});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        AlbumSignals.delivered(album);
    }

    private static String captureKey(Photo photo) {
        return photo.finished() ? photo.editedFrom() : photo.previewSource().key();
    }

    private static String stem(String name) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? name : name.substring(0, dot);
    }

    List<Group> list(String album, List<Photo> originals, Map<String, Photo> outputs) {
        Map<String, Photo> available = new HashMap<>();
        Map<String, String> byName = new HashMap<>();
        Map<String, Group> groups = new LinkedHashMap<>();
        try (Cursor rows = getReadableDatabase().query("delivery",
                new String[]{"photo", "name", "downloads", "last_sent", "capture"},
                "album=?", new String[]{album}, null, null, "last_sent DESC, name COLLATE NOCASE")) {
            if (rows.getCount() == 0) return new ArrayList<>();
            for (Photo photo : originals) {
                available.put(photo.key(), photo);
                if (photo.pairedRaw() || photo.format() == PhotoNames.Format.OTHER) continue;
                String base = stem(photo.name()).toLowerCase(Locale.ROOT);
                byName.merge(base, photo.key(), (a, b) -> "");
            }
            for (Photo photo : outputs.values()) available.put(photo.key(), photo);

            while (rows.moveToNext()) {
                String key = rows.getString(0);
                String name = rows.getString(1);
                String capture = rows.getString(4);
                Photo file = available.get(key);
                boolean finished = file != null ? file.finished() : name.startsWith(FINISHED);
                if (finished) name = name.substring(FINISHED.length());
                PhotoNames.Format format = PhotoNames.format(name);
                String title = stem(name);
                // Preserve a recorded pairing even when its JPG has since been removed.
                Photo source = available.get(capture == null ? key : capture);
                if (source != null) {
                    capture = captureKey(source);
                } else if (capture == null && format != PhotoNames.Format.OTHER) {
                    // Only v1 rows with no surviving file need the original download name.
                    String legacy = title.toLowerCase(Locale.ROOT);
                    capture = byName.getOrDefault(legacy, "legacy:" + legacy);
                }
                if (capture == null || capture.isEmpty()) capture = key;
                long sent = rows.getLong(3);
                Group group = groups.get(capture);
                if (group == null) {
                    group = new Group(capture, title, sent, new ArrayList<>());
                    groups.put(capture, group);
                }
                String label = finished ? "成片" : format == PhotoNames.Format.OTHER ? "原片" : format.name();
                group.files().add(new Item(name, label, rows.getInt(2), sent, file));
            }
        }
        // The first row in each group is its most recent delivery. Keep that order across groups.
        for (Group group : groups.values()) {
            group.files().sort(Comparator.comparingInt(item -> switch (item.format()) {
                case "RAW" -> 0;
                case "成片" -> 2;
                default -> 1;
            }));
        }
        return new ArrayList<>(groups.values());
    }
}
