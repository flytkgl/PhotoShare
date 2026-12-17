package app.photoshare;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

record CameraProfile(String name, int port, String username, String password) {
    private static final String SHARED = "shared_profile";

    static CameraProfile defaults() { return new CameraProfile("我的相机", 2121, "camera", Password.token(9)); }

    static CameraProfile load(Context context) {
        SharedPreferences preferences = preferences(context);
        CameraProfile saved = parse(preferences.getString(SHARED, null));
        if (saved != null || preferences.getAll().isEmpty()) return saved;

        // Albums are stored newest-first. Keep the first valid legacy configuration.
        for (AlbumStore.Album album : new AlbumStore(context).all()) {
            String legacy = preferences.getString(album.id(), null);
            CameraProfile profile = parse(legacy);
            if (profile != null) {
                preferences.edit().putString(SHARED, legacy).apply();
                return profile;
            }
        }
        return null;
    }

    private static CameraProfile parse(String saved) {
        if (saved == null) return null;
        try {
            JSONObject json = new JSONObject(saved);
            return new CameraProfile(json.getString("name"), json.getInt("port"), json.getString("username"),
                    json.getString("password"));
        } catch (JSONException invalid) {
            return null;
        }
    }

    boolean save(Context context) {
        try {
            String value = new JSONObject().put("name", name).put("port", port).put("username", username)
                    .put("password", password).toString();
            return preferences(context).edit().putString(SHARED, value).commit();
        } catch (JSONException invalid) {
            return false;
        }
    }

    boolean sameConnection(CameraProfile other) {
        return other != null && port == other.port && username.equals(other.username) && password.equals(other.password);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("camera_profiles", Context.MODE_PRIVATE);
    }
}
