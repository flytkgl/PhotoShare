package app.photoshare;

import static fi.iki.elonen.NanoHTTPD.Response.Status.OK;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Consumer;

/** A streamed HTTP attachment that reports to its caller whether every byte reached the client. */
final class DeliveryResponse extends fi.iki.elonen.NanoHTTPD.Response {
    private final DownloadInput input;
    private final Consumer<Boolean> onFinished;

    DeliveryResponse(String contentType, InputStream input, long expected, Consumer<Boolean> onFinished) {
        this(contentType, new DownloadInput(input, expected), onFinished);
    }

    private DeliveryResponse(String contentType, DownloadInput input, Consumer<Boolean> onFinished) {
        super(OK, contentType, input, -1);
        this.input = input;
        this.onFinished = onFinished;
    }

    @Override protected void send(OutputStream outputStream) {
        DownloadOutput output = new DownloadOutput(outputStream);
        boolean complete = false;
        try {
            super.send(output);
            complete = input.complete && !output.failed;
        } finally {
            onFinished.accept(complete);
        }
    }

    /** Counts bytes read from the file and refuses to confirm a short read. */
    static final class DownloadInput extends FilterInputStream {
        private final long expected;
        private long bytes;
        private boolean complete;

        DownloadInput(InputStream stream, long expected) {
            super(stream);
            this.expected = expected;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = in.read(buffer, offset, length);
            if (count > 0) bytes += count;
            if (count == -1) {
                PhotoArchive.requireComplete(expected, bytes);
                complete = true;
            }
            return count;
        }
    }

    /** Remembers any write failure so a broken client is never counted as delivered. */
    private static final class DownloadOutput extends FilterOutputStream {
        private boolean failed;

        DownloadOutput(OutputStream output) {
            super(output);
        }

        @Override public void write(int value) throws IOException {
            try { out.write(value); }
            catch (IOException problem) { failed = true; throw problem; }
        }

        @Override public void write(byte[] buffer, int offset, int length) throws IOException {
            try { out.write(buffer, offset, length); }
            catch (IOException problem) { failed = true; throw problem; }
        }

        @Override public void flush() throws IOException {
            try { out.flush(); }
            catch (IOException problem) { failed = true; throw problem; }
        }
    }
}
