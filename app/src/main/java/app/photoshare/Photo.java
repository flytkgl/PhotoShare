package app.photoshare;

import java.io.IOException;
import java.io.InputStream;

record Photo(String key, String name, long date, long size, Opener original, Renderer preview) {
    boolean sameFile(Photo other) {
        return key.equals(other.key) && name.equals(other.name) && date == other.date && size == other.size;
    }

    interface Opener {
        InputStream open() throws IOException;
    }

    interface Renderer {
        byte[] render(int longestEdge) throws IOException;
    }
}
