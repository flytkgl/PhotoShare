package app.photoshare;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

record Photo(String key, String name, long date, long size, Opener original, Renderer preview,
             PhotoNames.Format format, Photo partner, String editedFrom) {
    boolean finished() { return editedFrom != null; }
    String sourceId() { return previewSource().ratingKey(); }

    Photo(String key, String name, long date, long size, Opener original, Renderer preview) {
        this(key, name, date, size, original, preview, PhotoNames.format(name), null, null);
    }

    // Both sides reference the original, unpaired files. Never link the wrappers back to each other.
    static List<Photo> pair(List<Photo> files) {
        Map<String, Photo> raws = new HashMap<>();
        Map<String, Photo> jpgs = new HashMap<>();
        for (Photo file : files) {
            PhotoNames.Format format = file.format();
            if (format == PhotoNames.Format.OTHER) continue;
            Map<String, Photo> candidates = format == PhotoNames.Format.RAW ? raws : jpgs;
            String stem = file.stem();
            // Ambiguous names must stay separately accessible.
            candidates.put(stem, candidates.containsKey(stem) ? null : file);
        }
        if (raws.isEmpty() || jpgs.isEmpty()) return files;
        List<Photo> matched = new ArrayList<>(files.size());
        for (Photo file : files) {
            if (file.format == PhotoNames.Format.OTHER) {
                matched.add(file);
                continue;
            }
            String stem = file.stem();
            Photo raw = raws.get(stem);
            Photo jpg = jpgs.get(stem);
            if (raw == null || jpg == null) matched.add(file);
            else matched.add(new Photo(file.key, file.name, file.date, file.size, file.original, file.preview,
                    file.format, file == raw ? jpg : raw, null));
        }
        return matched;
    }

    private String stem() {
        int dot = name.lastIndexOf('.');
        return (dot < 0 ? name : name.substring(0, dot)).toLowerCase(Locale.ROOT);
    }

    boolean pairedRaw() { return partner != null && format == PhotoNames.Format.RAW; }

    Photo previewSource() { return pairedRaw() ? partner : this; }

    static int captureCount(List<Photo> files) {
        int count = 0;
        for (Photo photo : files) if (!photo.finished() && !photo.pairedRaw()) count++;
        return count;
    }

    String ratingKey() { return ratingKey(key, date, size); }
    static String ratingKey(String key,long date,long size) { return key + "\n" + date + "\n" + size; }

    boolean sameFile(Photo other) {
        return sameOriginal(other) && (partner == null ? other.partner == null
                : other.partner != null && partner.sameOriginal(other.partner));
    }

    private boolean sameOriginal(Photo other) {
        return key.equals(other.key) && name.equals(other.name) && date == other.date && size == other.size;
    }

    interface Opener {
        InputStream open() throws IOException;
        default boolean published() { return true; }
    }

    interface Renderer {
        byte[] render(int longestEdge) throws IOException;
    }
}
