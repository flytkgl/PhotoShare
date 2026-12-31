package app.photoshare;

import static app.photoshare.MainActivity.*;

import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** "已交付" tab: groups of files visitors downloaded, expandable to individual photos. */
final class DeliveryPanel {
    private final AlbumWorkbench bench;
    private final MainActivity activity;

    DeliveryPanel(AlbumWorkbench bench) {
        this.bench = bench;
        this.activity = bench.activity;
    }

    void show(LinearLayout screen, AlbumStore.Album album, int generation) {
        if (bench.folder == null || bench.deliveryError || bench.delivery.isEmpty()) {
            bench.message(screen, bench.folder == null ? "正在读取交付记录…" : bench.deliveryError ? "无法读取交付记录。" : "还没有下载记录。访客下载原图或 ZIP 后，照片会出现在这里。");
            return;
        }
        DateFormat dates = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        int count = Math.min(bench.delivery.size(), bench.deliveryLimit);
        List<Photo> previews = new ArrayList<>();
        Map<String, Integer> positions = new HashMap<>();
        for (DeliveryStore.Group group : bench.delivery) {
            for (DeliveryStore.Item item : group.files()) {
                if (item.photo() == null) continue;
                positions.put(item.photo().key(), previews.size());
                previews.add(item.photo());
            }
        }
        for (DeliveryStore.Group group : bench.delivery.subList(0, count)) {
            LinearLayout card = activity.card();
            card.setPadding(0, 0, 0, 0);
            LinearLayout header = activity.row();
            header.setPadding(activity.dp(12), activity.dp(10), activity.dp(10), activity.dp(10));
            header.setBackgroundResource(android.R.drawable.list_selector_background);
            header.addView(thumbnail(group.cover(), generation),
                    new LinearLayout.LayoutParams(activity.dp(52), activity.dp(52)));
            LinearLayout info = activity.column();
            TextView title = activity.text(group.title(), 16, TEXT, true);
            title.setMaxLines(1);
            title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            activity.add(info, title, 0);
            Set<String> formats = new LinkedHashSet<>();
            for (DeliveryStore.Item item : group.files()) formats.add(item.format());
            String summary = String.join(" + ", formats) + "  ·  " + dates.format(new Date(group.lastSent()));
            activity.add(info, activity.text(summary, 12, MUTED, false), 4);
            header.addView(info, activity.weighted(12));
            View arrow = new Glyph(activity, 19, MUTED);
            arrow.setPadding(activity.dp(7), 0, activity.dp(7), 0);
            header.addView(arrow, new LinearLayout.LayoutParams(activity.dp(32), activity.dp(32)));
            card.addView(header);
            LinearLayout files = activity.column();
            activity.add(card, files, 0);
            Runnable update = () -> {
                boolean open = bench.expandedDeliveries.contains(group.key());
                header.setSelected(open);
                header.setContentDescription(group.title() + "，" + summary + (open ? "，收起" : "，展开"));
                arrow.setRotation(open ? -90 : 90);
                title.setTextColor(open ? ACCENT : TEXT);
                files.setVisibility(open ? View.VISIBLE : View.GONE);
                if (!open || files.getChildCount() != 0) return;
                for (DeliveryStore.Item item : group.files()) {
                    View divider = new View(activity);
                    divider.setBackgroundColor(LINE);
                    files.addView(divider, new LinearLayout.LayoutParams(-1, activity.dp(1)));
                    activity.add(files, file(album, item, dates, previews, positions), 0);
                }
            };
            header.setOnClickListener(v -> {
                if (!bench.expandedDeliveries.add(group.key())) bench.expandedDeliveries.remove(group.key());
                update.run();
            });
            update.run();
            activity.add(screen, card, 9);
        }
        if (count < bench.delivery.size()) activity.add(screen, activity.button("查看更多记录", false, v -> {
            bench.deliveryLimit += AlbumWorkbench.DELIVERY_PAGE;
            activity.render();
        }), 12);
    }

    private View file(AlbumStore.Album album, DeliveryStore.Item item, DateFormat dates,
                      List<Photo> previews, Map<String, Integer> positions) {
        LinearLayout line = activity.row();
        line.setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10));
        TextView format = activity.text(item.format(), 12, ACCENT, true);
        format.setGravity(Gravity.CENTER);
        format.setBackground(activity.shape(Editor.FADED, Color.TRANSPARENT, 6));
        line.addView(format, new LinearLayout.LayoutParams(activity.dp(52), activity.dp(28)));
        LinearLayout info = activity.column();
        TextView name = activity.text(item.name(), 14, TEXT, false);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        activity.add(info, name, 0);
        String details = "下载 " + item.downloads() + " 次  ·  " + dates.format(new Date(item.lastSent()));
        activity.add(info, activity.text(details, 12, MUTED, false), 3);
        line.addView(info, activity.weighted(12));
        if (item.photo() == null) {
            activity.add(info, activity.text("原文件不可用", 12, MUTED, false), 3);
        } else {
            line.addView(new Glyph(activity, 19, MUTED),
                    new LinearLayout.LayoutParams(activity.dp(16), activity.dp(20)));
            line.setContentDescription("预览 " + item.format() + " " + item.name() + "，" + details);
            line.setBackgroundResource(android.R.drawable.list_selector_background);
            line.setOnClickListener(v -> new PhotoPreview(bench, album, previews, positions.get(item.photo().key()), false).show());
        }
        return line;
    }

    private View thumbnail(Photo photo, int generation) {
        ImageView image = bench.thumbnails.newImage();
        if (photo != null) bench.thumbnails.load(photo, generation, image);
        return bench.thumbnails.frame(image);
    }
}
