package app.photoshare;

import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class LivePhotos {
    record Snapshot(int revision, Map<Integer, Photo> photos) {}
    private record Entry(int id, Photo photo) {}

    private int nextId;
    private final Map<String, Entry> byKey = new HashMap<>();
    private volatile Snapshot snapshot = new Snapshot(0, Collections.emptyMap());

    Snapshot snapshot() { return snapshot; }

    synchronized boolean replace(List<Photo> files) {
        Map<Integer, Photo> updated = new LinkedHashMap<>();
        for (Photo file : files) {
            Entry previous = byKey.get(file.key());
            Entry current;
            if (previous == null) current = new Entry(nextId++, file);
            else if (previous.photo().sameFile(file)) current = previous;
            else current = new Entry(previous.id(), file);
            byKey.put(file.key(), current);
            updated.put(current.id(), current.photo());
        }
        byKey.values().removeIf(entry -> !updated.containsKey(entry.id()));
        if (sameOrder(snapshot.photos(), updated)) return false;
        snapshot = new Snapshot(snapshot.revision() + 1, Collections.unmodifiableMap(updated));
        return true;
    }

    private static boolean sameOrder(Map<Integer, Photo> first, Map<Integer, Photo> second) {
        if (first.size() != second.size()) return false;
        Iterator<Map.Entry<Integer, Photo>> before = first.entrySet().iterator();
        for (Map.Entry<Integer, Photo> after : second.entrySet()) {
            if (!before.next().equals(after)) return false;
        }
        return true;
    }
}
