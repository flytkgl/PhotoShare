package app.photoshare;

import java.util.regex.Pattern;

final class PhotoNames {
    enum Format { RAW, JPG, OTHER }
    static final String UPLOAD_PREFIX = ".photoshare-upload-";
    private static final String RAW = "dng|cr[23w]|nef|nrw|arw|srf|sr2|raf|orf|rw2|pef|raw|rwl|srw|x3f";
    private static final Pattern IMAGE = Pattern.compile(
            ".+\\.(?:(jpe?g)|(" + RAW + ")|png|gif|webp|bmp|heic|heif|hif|avif|tiff?)$",
            Pattern.CASE_INSENSITIVE);

    private PhotoNames() {}

    static boolean isPhoto(String filename) { return IMAGE.matcher(filename).matches(); }

    static Format format(String name) {
        var match = IMAGE.matcher(name);
        if (!match.matches()) return Format.OTHER;
        if (match.group(1) != null) return Format.JPG;
        return match.group(2) != null ? Format.RAW : Format.OTHER;
    }

    static boolean validUpload(String filename) {
        return filename.length() <= 160 && !filename.startsWith(".") && isPhoto(filename)
                && filename.equals(filename.trim()) && !filename.matches(".*[\\p{Cntrl}/\\\\:*?\"<>|].*");
    }
}
