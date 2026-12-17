package app.photoshare;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class AlbumStore {
    record Album(String id, String name, Uri folder, String password) {
        boolean locked() {
            return !password.isEmpty();
        }
    }

    private final SharedPreferences preferences;

    AlbumStore(Context context) {
        preferences = context.getSharedPreferences("albums", Context.MODE_PRIVATE);
    }

    List<Album> all() {
        List<Album> albums = new ArrayList<>();
        try {
            JSONArray saved = new JSONArray(preferences.getString("items", "[]"));
            for (int i = 0; i < saved.length(); i++) {
                JSONObject item = saved.getJSONObject(i);
                albums.add(new Album(item.getString("id"), item.getString("name"),
                        Uri.parse(item.getString("folder")), item.optString("password")));
            }
        } catch (JSONException failure) {
            throw new IllegalStateException("无法读取相册记录", failure);
        }
        return albums;
    }

    Album find(String id) {
        for (Album album : all()) {
            if (album.id().equals(id)) return album;
        }
        return null;
    }

    boolean save(Album album) {
        List<Album> albums = all();
        int index = 0;
        while (index < albums.size() && !albums.get(index).id().equals(album.id())) index++;
        if (index == albums.size()) albums.add(0, album);
        else albums.set(index, album);
        return write(albums);
    }

    boolean remove(Album album) {
        List<Album> albums = all();
        albums.removeIf(item -> item.id().equals(album.id()));
        return write(albums);
    }

    private boolean write(List<Album> albums) {
        JSONArray saved = new JSONArray();
        try {
            for (Album album : albums) {
                saved.put(new JSONObject().put("id", album.id()).put("name", album.name())
                        .put("folder", album.folder().toString()).put("password", album.password()));
            }
        } catch (JSONException failure) {
            throw new IllegalStateException(failure);
        }
        return preferences.edit().putString("items", saved.toString()).commit();
    }
}
