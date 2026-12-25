package app.photoshare;

import java.util.Map;

interface PhotoRatings {
    record Snapshot(long revision, Map<String, Integer> values) {
        int stars(Photo photo) {
            if (photo.partner() == null) return values.getOrDefault(photo.ratingKey(), 0);
            Photo jpg = photo.previewSource();
            Photo raw = photo.pairedRaw() ? photo : photo.partner();
            return values.getOrDefault(jpg.ratingKey(), values.getOrDefault(raw.ratingKey(), 0));
        }
    }

    Snapshot snapshot();

    void set(Photo photo, int stars);
}
