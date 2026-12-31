package app.photoshare;

import org.json.JSONException;
import org.json.JSONObject;

/** Live progress for one ZIP download request; polled by the visitor page. */
final class ArchiveProgress {
    private final int total;
    volatile int packed;
    volatile long bytes;
    private volatile String state = "streaming";

    ArchiveProgress(int total) {
        this.total = total;
    }

    void finish(boolean complete) {
        state = complete ? "sent" : "failed";
    }

    boolean finished() {
        return !"streaming".equals(state);
    }

    JSONObject json() throws JSONException {
        return new JSONObject().put("state", state).put("total", total)
                .put("packed", packed).put("bytes", bytes);
    }
}
