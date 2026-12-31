package app.photoshare;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Packages the selected photos as an uncompressed ZIP on a producer thread so the HTTP
 * response can stream while the archive is still being built.
 */
final class PhotoArchive {
    private PhotoArchive() {}

    static InputStream open(List<Photo> photos, Semaphore archives, ArchiveProgress progress) throws IOException {
        return new ArchiveInput(photos, archives, progress);
    }

    /** Single downloads and ZIP entries share this check so a truncated photo is never delivered. */
    static void requireComplete(long expected, long actual) throws IOException {
        if (expected > 0 && actual != expected) throw new IOException("照片文件不完整");
    }

    static String uniqueName(String filename, Set<String> names) {
        String safe = ShareServer.safeName(filename, "photo");
        if (names.add(safe.toLowerCase(Locale.ROOT))) return safe;
        int dot = safe.lastIndexOf('.');
        String stem = dot > 0 ? safe.substring(0, dot) : safe;
        String extension = dot > 0 ? safe.substring(dot) : "";
        int counter = 2;
        while (true) {
            String candidate = stem + " (" + counter++ + ")" + extension;
            if (names.add(candidate.toLowerCase(Locale.ROOT))) return candidate;
        }
    }

    private static final class ArchiveInput extends PipedInputStream {
        private volatile IOException failure;

        ArchiveInput(List<Photo> photos, Semaphore archives, ArchiveProgress progress) throws IOException {
            super(64 * 1024);
            PipedOutputStream sink = new PipedOutputStream(this);
            Thread producer = new Thread(() -> writeArchive(photos, archives, progress, sink), "PhotoShare ZIP");
            producer.setDaemon(true);
            producer.start();
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = super.read(bytes, offset, length);
            if (count < 0 && failure != null) throw failure;
            return count;
        }

        private void writeArchive(List<Photo> photos, Semaphore archives, ArchiveProgress progress,
                                  PipedOutputStream sink) {
            try (PipedOutputStream output = sink;
                 ZipOutputStream zip = new ZipOutputStream(new FilterOutputStream(output) {
                     @Override public void write(byte[] data, int offset, int length) throws IOException {
                         if (failure != null) throw failure;
                         out.write(data, offset, length);
                     }
                     @Override public void write(int value) throws IOException {
                         if (failure != null) throw failure;
                         out.write(value);
                     }
                 })) {
                zip.setLevel(Deflater.NO_COMPRESSION);
                try {
                    Set<String> names = new HashSet<>();
                    Set<String> finishedNames = new HashSet<>();
                    boolean hasResults = photos.stream().anyMatch(Photo::finished);
                    byte[] buffer = new byte[64 * 1024];
                    for (Photo photo : photos) {
                        try (InputStream image = photo.original().open()) {
                            String folder = photo.finished() ? "成片/" : hasResults ? "原片/" : "";
                            String name = uniqueName(photo.name(), photo.finished() ? finishedNames : names);
                            ZipEntry entry = new ZipEntry(folder + name);
                            if (photo.date() > 0) entry.setTime(photo.date());
                            zip.putNextEntry(entry);
                            long written = 0;
                            int count;
                            while ((count = image.read(buffer)) != -1) {
                                zip.write(buffer, 0, count);
                                written += count;
                                progress.bytes += count;
                            }
                            requireComplete(photo.size(), written);
                            zip.closeEntry();
                        }
                        progress.packed++;
                    }
                } catch (IOException | RuntimeException problem) {
                    failure = new IOException("无法完成相册下载", problem);
                }
            } catch (IOException problem) {
                if (failure == null) failure = problem;
            } finally {
                archives.release();
            }
        }
    }
}
