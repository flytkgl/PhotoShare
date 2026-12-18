package app.photoshare;

import java.util.Map;

interface PhotoRatings {
    record Snapshot(long revision, Map<String, Integer> values) {
        int stars(Photo photo) { return values.getOrDefault(photo.ratingKey(), 0); }
    }

    Snapshot snapshot();

    void set(Photo photo, int stars);
}
