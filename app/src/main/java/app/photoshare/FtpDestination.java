package app.photoshare;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.function.Predicate;

final class FtpDestination<T> {
    record Status<T>(T current, T pending, int received, String last) {}
    enum Invalidation { CURRENT, PENDING, NONE }

    private T current;
    private T pending;
    private boolean approved;
    private boolean closed;
    private int uploading;
    private int received;
    private String last;

    FtpDestination(T initial) { current = initial; }

    synchronized Status<T> status() { return new Status<>(current, pending, received, last); }

    synchronized void request(T target) {
        pending = target;
        approved = false;
    }

    synchronized void approve() {
        approved = true;
        switchIfReady();
    }

    synchronized void cancel() {
        pending = null;
        approved = false;
        notifyAll();
    }

    synchronized Invalidation invalidate(Predicate<T> matches) {
        if (matches.test(current)) {
            close();
            return Invalidation.CURRENT;
        }
        if (pending != null && matches.test(pending)) {
            cancel();
            return Invalidation.PENDING;
        }
        return Invalidation.NONE;
    }

    synchronized T beginUpload() throws IOException {
        try {
            while (pending != null && !closed) wait();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Upload interrupted while waiting for its destination");
        }
        if (closed) throw new IOException("Camera FTP stopped");
        uploading++;
        return current;
    }

    synchronized void finishUpload(String filename) {
        if (filename != null) {
            last = filename;
            received++;
        }
        uploading--;
        switchIfReady();
    }

    private void switchIfReady() {
        if (closed || pending == null || !approved || uploading != 0) return;
        current = pending;
        received = 0;
        last = null;
        cancel();
    }

    synchronized void close() {
        closed = true;
        cancel();
    }
}
