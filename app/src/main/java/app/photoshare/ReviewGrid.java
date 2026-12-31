package app.photoshare;

import static app.photoshare.MainActivity.*;

import android.graphics.drawable.InsetDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Paged grid of review tiles with lazy thumbnail loading and rating badges. */
final class ReviewGrid {
    private record Tile(Photo photo, View view, ImageView image, TextView rating) {}

    final LinearLayout view;
    final List<Photo> photos;
    private final AlbumWorkbench bench;
    private final MainActivity activity;
    private final AlbumStore.Album album;
    private final int generation;
    private final int columns;
    private final int tileHeight;
    private final List<List<Tile>> rows = new ArrayList<>();
    private int rendered;
    private int loadedFrom;
    private int loadedTo;

    ReviewGrid(AlbumWorkbench bench, AlbumStore.Album album, List<Photo> photos, int generation) {
        this.bench = bench;
        this.activity = bench.activity;
        this.album = album;
        this.photos = photos;
        this.generation = generation;
        this.view = activity.column();
        int width = activity.getResources().getConfiguration().screenWidthDp;
        columns = width >= 640 ? 5 : 3;
        tileHeight = Math.min(148, (width - 2 * activity.screenGutterDp() - (columns - 1) * 4) / columns);
    }

    boolean hasMore() {
        return rendered < photos.size();
    }

    void updateRatings() {
        for (List<Tile> row : rows) {
            for (Tile tile : row) updateRatingBadge(tile.rating(), tile.photo());
        }
    }

    void appendThrough(int count) {
        // Keep non-final batches aligned to whole rows, including on tablets.
        int limit = Math.min(((count + columns - 1) / columns) * columns, photos.size());
        while (rendered < limit) {
            LinearLayout row = activity.row();
            row.setGravity(Gravity.TOP);
            List<Tile> tiles = new ArrayList<>(columns);
            for (int slot = 0; slot < columns; slot++) {
                LinearLayout.LayoutParams position = activity.weighted(slot == 0 ? 0 : 4);
                if (rendered < limit) {
                    Tile tile = photoTile(photos, rendered++, tileHeight);
                    tiles.add(tile);
                    row.addView(tile.view(), position);
                } else {
                    position.height = 1;
                    row.addView(new View(activity), position);
                }
            }
            rows.add(tiles);
            activity.add(view, row, rows.size() == 1 ? 0 : 4);
        }
        bench.photoLimit = Math.max(bench.photoLimit, rendered);
    }

    void loadThumbnails(int viewportTop, int viewportBottom) {
        int margin = activity.dp(180);
        int from = firstRowAfter(viewportTop - view.getTop() - margin);
        int to = firstRowAfter(viewportBottom - view.getTop() + margin) + 1;
        to = Math.min(rows.size(), to);
        for (int row = loadedFrom; row < loadedTo; row++) {
            if (row < from || row >= to) {
                for (Tile tile : rows.get(row)) bench.thumbnails.reset(tile.image());
            }
        }
        for (int row = from; row < to; row++) {
            if (row < loadedFrom || row >= loadedTo) {
                for (Tile tile : rows.get(row)) {
                    bench.thumbnails.load(reviewSource(tile.photo()), generation, tile.image());
                }
            }
        }
        loadedFrom = from;
        loadedTo = to;
    }

    private int firstRowAfter(int y) {
        int start = 0;
        int end = rows.size();
        while (start < end) {
            int middle = (start + end) / 2;
            if (view.getChildAt(middle).getBottom() <= y) start = middle + 1;
            else end = middle;
        }
        return start;
    }

    private Photo reviewSource(Photo source) {
        Photo edited = bench.edits.image(source);
        return edited != null ? edited : source;
    }

    private Tile photoTile(List<Photo> list, int index, int height) {
        Photo photo = list.get(index);
        LinearLayout tile = activity.column();
        ImageView image = bench.thumbnails.newImage();
        FrameLayout cover = bench.thumbnails.frame(image);
        if (photo.partner() != null || photo.format() == PhotoNames.Format.RAW) {
            String label = bench.filters.format == 0 && photo.partner() != null ? "RAW+JPG" : photo.format().name();
            TextView format = activity.text(label, 10, TEXT, true);
            format.setBackground(activity.shape(AlbumWorkbench.BADGE, 0x33ffffff, 5));
            format.setPadding(activity.dp(5), activity.dp(2), activity.dp(5), activity.dp(2));
            FrameLayout.LayoutParams tag = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            tag.setMargins(activity.dp(4), activity.dp(4), 0, 0);
            cover.addView(format, tag);
        }
        TextView rating = activity.compactButton("", false, v -> bench.chooseRating(album, photo));
        rating.setTextSize(12);
        rating.setBackground(new InsetDrawable(activity.buttonBackground(AlbumWorkbench.BADGE, 0x33ffffff, 7), activity.dp(4), activity.dp(8),
                activity.dp(4), activity.dp(8)));
        rating.setPadding(0, 0, 0, 0);
        FrameLayout.LayoutParams badge = new FrameLayout.LayoutParams(activity.dp(44), activity.dp(44),
                Gravity.BOTTOM | Gravity.END);
        cover.addView(rating, badge);
        updateRatingBadge(rating, photo);
        tile.addView(cover, new LinearLayout.LayoutParams(-1, activity.dp(height)));
        TextView caption = activity.text(photo.name(), 11, MUTED, false);
        caption.setSingleLine();
        caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
        activity.add(tile, caption, 2);
        tile.setFocusable(true);
        tile.setOnClickListener(v -> new PhotoPreview(bench, album, photos, index, true).show());
        String status = bench.editLabel(photo);
        if (!status.isEmpty()) {
            boolean failed = bench.edits.edit(photo).failed();
            TextView stamp = activity.text(status, 10, failed ? ERROR : ACCENT, true);
            stamp.setBackground(activity.shape(failed ? AlbumWorkbench.BADGE : 0xed203933, 0, 5));
            stamp.setPadding(activity.dp(4), activity.dp(2), activity.dp(4), activity.dp(2));
            FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            corner.setMargins(activity.dp(4), 0, 0, activity.dp(6));
            cover.addView(stamp, corner);
        }
        tile.setContentDescription("预览 " + photo.name() + (status.isEmpty() ? "" : "，" + status));
        return new Tile(photo, tile, image, rating);
    }

    private void updateRatingBadge(TextView badge, Photo photo) {
        int stars = bench.ratings.stars(photo);
        badge.setText(stars == 0 ? "☆" : "★ " + stars);
        badge.setTextColor(stars == 0 ? TEXT : ACCENT);
        badge.setContentDescription("评分 " + photo.name() + "，" + PhotoFilters.RATING[stars + 1]);
    }
}
