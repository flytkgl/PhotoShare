package app.photoshare;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

final class DeliveryStore extends SQLiteOpenHelper {
    record Item(String photoKey, String name, int downloads, long lastSent) {}
    private static DeliveryStore instance;

    private DeliveryStore(Context context) { super(context, "deliveries.db", null, 1); }

    static synchronized DeliveryStore get(Context context) {
        if (instance == null) instance = new DeliveryStore(context.getApplicationContext());
        return instance;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE delivery (album TEXT NOT NULL, photo TEXT NOT NULL, name TEXT NOT NULL, "
                + "downloads INTEGER NOT NULL, last_sent INTEGER NOT NULL, PRIMARY KEY(album, photo))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported delivery schema");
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
                item.put("name", photo.name());
                item.put("downloads", 0);
                item.put("last_sent", now);
                db.insertWithOnConflict("delivery", null, item, SQLiteDatabase.CONFLICT_IGNORE);
                db.execSQL("UPDATE delivery SET downloads=downloads+1, last_sent=?, name=? WHERE album=? AND photo=?",
                        new Object[]{now, photo.name(), album, photo.key()});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        AlbumSignals.delivered(album);
    }

    List<Item> list(String album) {
        List<Item> result = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().query("delivery", new String[]{"photo", "name", "downloads", "last_sent"},
                "album=?", new String[]{album}, null, null, "last_sent DESC, name COLLATE NOCASE")) {
            while (rows.moveToNext()) result.add(new Item(rows.getString(0), rows.getString(1), rows.getInt(2), rows.getLong(3)));
        }
        return result;
    }
}
