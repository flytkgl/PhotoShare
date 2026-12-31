package app.photoshare;

import java.util.ArrayList;
import java.util.List;

/** Rating, format and edit-state filters applied to the review grid. */
final class PhotoFilters {
    static final String[] RATING = {"全部星级", "未评级", "1 星", "2 星", "3 星", "4 星", "5 星"};
    static final String[] FORMAT = {"全部格式", "RAW", "JPG"};
    static final String[] EDIT = {"全部修图", "已修", "未修", "已撤回", "失败"};

    int rating = -1;
    int format;
    int edit;

    boolean active() { return rating >= 0 || format != 0 || edit != 0; }

    void reset() {
        rating = -1;
        format = 0;
        edit = 0;
    }

    boolean matchesEdit(Photo source, EditStore.AlbumEdits edits) {
        EditStore.Edit entry = edits.edit(source);
        return switch (edit) {
            case 1 -> entry != null && edits.image(source) != null;
            case 2 -> entry == null || (!entry.pending() && !entry.failed() && edits.image(source) == null);
            case 3 -> entry != null && !entry.visible() && edits.image(source) != null;
            case 4 -> entry != null && entry.failed();
            default -> true;
        };
    }

    List<Photo> apply(List<Photo> photos, int captures, PhotoRatings.Snapshot ratings, EditStore.AlbumEdits edits) {
        if (edit == 0 && rating < 0 && format == 0 && captures == photos.size()) return photos;
        List<Photo> matches = new ArrayList<>();
        for (Photo photo : photos) {
            if (!matchesEdit(photo, edits)) continue;
            if (format == 0 && photo.pairedRaw()) continue;
            if (format == 1 && photo.format() != PhotoNames.Format.RAW) continue;
            if (format == 2 && photo.format() != PhotoNames.Format.JPG) continue;
            if (rating < 0 || ratings.stars(photo) == rating) matches.add(photo);
        }
        return matches;
    }
}
