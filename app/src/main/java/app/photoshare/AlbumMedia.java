package app.photoshare;

import static android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME;
import static android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID;
import static android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED;
import static android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE;
import static android.provider.DocumentsContract.Document.COLUMN_SIZE;
import static android.provider.DocumentsContract.Document.COLUMN_FLAGS;
import static android.provider.DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE;
import static android.provider.DocumentsContract.Document.MIME_TYPE_DIR;

import android.content.ContentResolver;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;

import androidx.exifinterface.media.ExifInterface;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

final class AlbumMedia {
    private static final String[] COLUMNS = {COLUMN_DOCUMENT_ID, COLUMN_DISPLAY_NAME,
            COLUMN_MIME_TYPE, COLUMN_LAST_MODIFIED, COLUMN_SIZE};

    private AlbumMedia() {}

    static Uri grant(Uri folder) {
        return DocumentsContract.buildTreeDocumentUri(folder.getAuthority(), DocumentsContract.getTreeDocumentId(folder));
    }

    static Uri directory(Uri folder) {
        if (folder.getPathSegments().size() >= 4) return folder;
        return DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder));
    }

    static Uri folderIdentity(Uri folder) {
        return DocumentsContract.buildDocumentUri(folder.getAuthority(), DocumentsContract.getDocumentId(directory(folder)));
    }

    static Uri children(Uri folder) {
        return DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getDocumentId(directory(folder)));
    }

    static boolean hasWriteGrant(ContentResolver resolver, Uri folder) {
        Uri grant = grant(folder);
        for (UriPermission permission : resolver.getPersistedUriPermissions()) {
            if (permission.getUri().equals(grant) && permission.isWritePermission()) return true;
        }
        return false;
    }

    static boolean canCreate(ContentResolver resolver, Uri folder) {
        if (!hasWriteGrant(resolver, folder)) return false;
        try (Cursor rows = resolver.query(directory(folder), new String[]{COLUMN_FLAGS}, null, null, null)) {
            return rows != null && rows.moveToFirst() && (rows.getLong(0) & FLAG_DIR_SUPPORTS_CREATE) != 0;
        }
    }

    static String folderName(ContentResolver resolver, Uri folder) {
        try (Cursor rows = resolver.query(directory(folder), new String[]{COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (rows != null && rows.moveToFirst() && !rows.isNull(0)) return rows.getString(0);
        }
        return "新相册";
    }

    static String folderAccessPath(Context context, Uri folder) {
        Uri document = directory(folder);
        String id = DocumentsContract.getDocumentId(document);
        if ("com.android.providers.downloads.documents".equals(document.getAuthority()) && id.startsWith("raw:/")) {
            return id.substring("raw:".length());
        }
        if ("com.android.externalstorage.documents".equals(document.getAuthority())) {
            int separator = id.indexOf(':');
            if (separator >= 0) {
                File root = storageRoot(context, id.substring(0, separator));
                if (root != null) return new File(root, id.substring(separator + 1)).getPath();
            }
        }
        return document.toString();
    }

    private static File storageRoot(Context context, String volumeId) {
        if ("primary".equals(volumeId)) return Environment.getExternalStorageDirectory();
        StorageManager manager = context.getSystemService(StorageManager.class);
        if (manager == null) return null;
        for (StorageVolume volume : manager.getStorageVolumes()) {
            if (volumeId.equalsIgnoreCase(volume.getUuid())) {
                if (Build.VERSION.SDK_INT >= 30) return volume.getDirectory();
                return new File("/storage", volume.getUuid());
            }
        }
        return null;
    }

    static List<Photo> scan(ContentResolver resolver, Uri folder) throws IOException {
        List<Photo> photos = new ArrayList<>();
        try (Cursor rows = resolver.query(children(folder), COLUMNS, null, null, null)) {
            if (rows == null) throw new IOException("无法打开文件夹");
            while (rows.moveToNext()) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("已停止读取");
                String name = rows.getString(1);
                String mime = rows.getString(2);
                if (name == null || name.trim().isEmpty() || MIME_TYPE_DIR.equals(mime)) continue;
                if (name.startsWith(PhotoNames.UPLOAD_PREFIX)
                        || ((mime == null || !mime.startsWith("image/")) && !PhotoNames.isPhoto(name))) {
                    continue;
                }
                String id = rows.getString(0);
                Uri image = DocumentsContract.buildDocumentUriUsingTree(folder, id);
                String key = DocumentsContract.buildDocumentUri(folder.getAuthority(), id).toString();
                photos.add(new Photo(key, name, rows.getLong(3), rows.getLong(4), () -> open(resolver, image),
                        edge -> render(resolver, image, edge)));
            }
        }
        photos.sort(Comparator.comparingLong(Photo::date).reversed()
                .thenComparing(Photo::name, String.CASE_INSENSITIVE_ORDER));
        return Photo.pair(photos);
    }

    static boolean delete(ContentResolver resolver, Uri folder, Photo photo) throws IOException {
        if (!hasWriteGrant(resolver, folder)) return false;
        Uri target = photoDocument(folder, photo);
        try (Cursor row = resolver.query(target, new String[]{COLUMN_DISPLAY_NAME, COLUMN_LAST_MODIFIED, COLUMN_SIZE},
                null, null, null)) {
            if (row == null || !row.moveToFirst() || !photo.name().equals(row.getString(0))
                    || photo.date() != row.getLong(1) || photo.size() != row.getLong(2)) return false;
        }
        return DocumentsContract.deleteDocument(resolver, target);
    }

    static Uri photoDocument(Uri folder, Photo photo) {
        String id = DocumentsContract.getDocumentId(Uri.parse(photo.key()));
        return DocumentsContract.buildDocumentUriUsingTree(folder, id);
    }

    static Uri createFolder(ContentResolver resolver, Uri parent, String name) throws IOException {
        if (name.isEmpty() || name.length() > 70 || name.startsWith(".")
                || name.matches(".*[\\p{Cntrl}/\\\\:*?\"<>|].*")) throw new IllegalArgumentException();
        Uri result = DocumentsContract.createDocument(resolver, directory(parent), MIME_TYPE_DIR, name);
        if (result == null) throw new IOException("无法新建文件夹");
        return DocumentsContract.buildDocumentUriUsingTree(parent, DocumentsContract.getDocumentId(result));
    }

    record Upload(String name,Uri document) {
        String sourceId(ContentResolver resolver)throws IOException{
            // Match the DocumentsProvider metadata and canonical ID used in scan(), including renamed duplicates.
            try(Cursor row=resolver.query(document,new String[]{COLUMN_LAST_MODIFIED,COLUMN_SIZE},null,null,null)){
                if(row==null || !row.moveToFirst())throw new IOException("无法读取已接收的照片信息");
                String key=DocumentsContract.buildDocumentUri(document.getAuthority(),
                        DocumentsContract.getDocumentId(document)).toString();
                return Photo.ratingKey(key,row.getLong(0),row.getLong(1));
            }
        }
    }

    static Upload receive(ContentResolver resolver, Uri folder, String name, InputStream input, long expected)
            throws IOException {
        if (!PhotoNames.validUpload(name)) throw new IOException("Unsupported photo name");
        Uri temporary = DocumentsContract.createDocument(resolver, directory(folder), "application/octet-stream",
                PhotoNames.UPLOAD_PREFIX + UUID.randomUUID() + ".part");
        if (temporary == null) throw new IOException("Could not write to the album folder");
        boolean published = false;
        try {
            long total = 0;
            try (OutputStream output = resolver.openOutputStream(temporary, "w")) {
                if (output == null) throw new IOException("Could not open upload file");
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (Thread.currentThread().isInterrupted() || (expected >= 0 && total > expected)) {
                        throw new IOException("Upload interrupted or unexpected size");
                    }
                    output.write(buffer, 0, count);
                }
            }
            if (total == 0 || (expected >= 0 && total != expected) || Thread.currentThread().isInterrupted()) {
                throw new IOException("Incomplete upload");
            }
            Upload saved = publishUpload(resolver, folder, temporary, name);
            published = true;
            return saved;
        } finally {
            if (!published) {
                try { DocumentsContract.deleteDocument(resolver, temporary); }
                catch (IOException | RuntimeException ignored) { /* A revoked folder may be inaccessible. */ }
            }
        }
    }

    private static synchronized Upload publishUpload(ContentResolver resolver, Uri folder, Uri temporary, String name)
            throws IOException {
        Set<String> names = new HashSet<>();
        try (Cursor rows = resolver.query(children(folder), new String[]{COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (rows == null) throw new IOException("Could not read the album folder");
            while (rows.moveToNext()) {
                if (!rows.isNull(0)) names.add(rows.getString(0).toLowerCase(Locale.ROOT));
            }
        }
        String target = name;
        int dot = name.lastIndexOf('.');
        int suffix = 2;
        while (names.contains(target.toLowerCase(Locale.ROOT))) {
            target = name.substring(0, dot) + " (" + suffix++ + ")" + name.substring(dot);
        }
        Uri saved = DocumentsContract.renameDocument(resolver, temporary, target);
        if (saved == null) throw new IOException("The provider could not finalize the upload");
        return new Upload(target,saved);
    }

    private static InputStream open(ContentResolver resolver, Uri image) throws IOException {
        InputStream stream = resolver.openInputStream(image);
        if (stream == null) throw new FileNotFoundException("照片已不可用");
        return stream;
    }

    static byte[] render(ContentResolver resolver, Uri image, int edge) throws IOException {
        Bitmap bitmap = Build.VERSION.SDK_INT >= 28 ? decode(resolver, image, edge)
                : decodeLegacy(resolver, image, edge);
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            boolean alpha = bitmap.hasAlpha();
            Bitmap.CompressFormat format = alpha ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG;
            if (!bitmap.compress(format, 86, bytes)) throw new IOException("无法生成预览");
            return bytes.toByteArray();
        } finally {
            bitmap.recycle();
        }
    }

    @android.annotation.TargetApi(28)
    private static Bitmap decode(ContentResolver resolver, Uri image, int edge) throws IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, image), (decoder, info, source) -> {
            int width = info.getSize().getWidth();
            int height = info.getSize().getHeight();
            int longest = Math.max(width, height);
            if (longest > edge) {
                double scale = (double) edge / longest;
                decoder.setTargetSize(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)));
            }
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }

    static Bitmap decodeLegacy(ContentResolver resolver, Uri image, int edge) throws IOException {
        return decodeLegacy(resolver,image,edge,Long.MAX_VALUE,false);
    }
    static Bitmap decodeLegacy(ContentResolver resolver,Uri image,int edge,long maxPixels,boolean mutable) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream input = open(resolver, image)) {
            BitmapFactory.decodeStream(input, null, options);
        }
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / (long) options.inSampleSize > edge * 2L ||
                ((long)options.outWidth*options.outHeight/options.inSampleSize/options.inSampleSize)>maxPixels) {
            options.inSampleSize *= 2;
        }
        options.inJustDecodeBounds = false;
        options.inMutable = mutable;
        Bitmap photo;
        try (InputStream input = open(resolver, image)) {
            photo = BitmapFactory.decodeStream(input, null, options);
        }
        if (photo == null) throw new IOException("此照片格式无法预览");
        Matrix transform = new Matrix();
        float scale = Math.min(1f, (float) edge / Math.max(photo.getWidth(), photo.getHeight()));
        transform.setScale(scale, scale);
        switch (orientation(resolver, image)) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.postScale(-1, 1);
            case ExifInterface.ORIENTATION_ROTATE_180 -> transform.postRotate(180);
            case ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.postScale(1, -1);
            case ExifInterface.ORIENTATION_TRANSPOSE -> { transform.postRotate(90); transform.postScale(-1, 1); }
            case ExifInterface.ORIENTATION_ROTATE_90 -> transform.postRotate(90);
            case ExifInterface.ORIENTATION_TRANSVERSE -> { transform.postRotate(-90); transform.postScale(-1, 1); }
            case ExifInterface.ORIENTATION_ROTATE_270 -> transform.postRotate(-90);
        }
        Bitmap result = Bitmap.createBitmap(photo, 0, 0, photo.getWidth(), photo.getHeight(), transform, true);
        if (result != photo) photo.recycle();
        return result;
    }

    static int orientation(ContentResolver resolver, Uri image) {
        try (InputStream input = open(resolver, image)) {
            return new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException ignored) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }
}
