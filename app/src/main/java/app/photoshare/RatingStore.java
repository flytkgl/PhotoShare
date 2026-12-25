package app.photoshare;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

final class RatingStore extends SQLiteOpenHelper {
    private static RatingStore instance;
    private final Map<String, PhotoRatings.Snapshot> albums = new HashMap<>();

    private RatingStore(Context context) { super(context, "ratings.db", null, 1); }

    static synchronized RatingStore get(Context context) {
        if (instance == null) instance = new RatingStore(context.getApplicationContext());
        return instance;
    }

    PhotoRatings forAlbum(String album) {
        return new PhotoRatings() {
            @Override public Snapshot snapshot() { return read(album); }
            @Override public void set(Photo photo, int stars) { write(album, photo, stars); }
        };
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE rating (album TEXT NOT NULL, photo TEXT NOT NULL, "
                + "stars INTEGER NOT NULL CHECK(stars BETWEEN 1 AND 5), PRIMARY KEY(album, photo))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported rating schema");
    }

    private synchronized PhotoRatings.Snapshot read(String album) {
        PhotoRatings.Snapshot cached = albums.get(album);
        if (cached != null) return cached;
        Map<String, Integer> values = new HashMap<>();
        try (Cursor rows = getReadableDatabase().query("rating", new String[]{"photo", "stars"},
                "album=?", new String[]{album}, null, null, null)) {
            while (rows.moveToNext()) values.put(rows.getString(0), rows.getInt(1));
        }
        PhotoRatings.Snapshot result = new PhotoRatings.Snapshot(0, Collections.unmodifiableMap(values));
        albums.put(album, result);
        return result;
    }

    private synchronized void write(String album, Photo photo, int stars) {
        if (stars < 0 || stars > 5) throw new IllegalArgumentException("Invalid star rating");
        PhotoRatings.Snapshot current = read(album);
        if (current.values().getOrDefault(photo.ratingKey(), 0) == stars
                && (photo.partner() == null || current.values().getOrDefault(photo.partner().ratingKey(), 0) == stars)) return;
        SQLiteDatabase db = getWritableDatabase();
        Map<String, Integer> values = new HashMap<>(current.values());
        db.beginTransaction();
        try {
            saveRating(db, values, album, photo.ratingKey(), stars);
            if (photo.partner() != null) saveRating(db, values, album, photo.partner().ratingKey(), stars);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        albums.put(album, new PhotoRatings.Snapshot(current.revision() + 1, Collections.unmodifiableMap(values)));
        AlbumSignals.rated(album);
    }

    private static void saveRating(SQLiteDatabase db, Map<String, Integer> values, String album, String key, int stars) {
        if (stars == 0) {
            db.delete("rating", "album=? AND photo=?", new String[]{album, key});
            values.remove(key);
        } else {
            ContentValues row = new ContentValues();
            row.put("album", album);
            row.put("photo", key);
            row.put("stars", stars);
            db.replaceOrThrow("rating", null, row);
            values.put(key, stars);
        }
    }
}
