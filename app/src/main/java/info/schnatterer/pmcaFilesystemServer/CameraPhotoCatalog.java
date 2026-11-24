package info.schnatterer.pmcaFilesystemServer;

import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.os.Environment;

import com.sony.scalar.graphics.AvindexGraphics;
import com.sony.scalar.media.AvindexContentInfo;
import com.sony.scalar.provider.AvindexStore;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Request-local native catalog cursors; deliberately independent of the sync cursor. */
class CameraPhotoCatalog {
    private static final String DATE = "content_created_utc_date_time";
    private final Context context;

    CameraPhotoCatalog(Context context) {
        this.context = context == null ? null : context.getApplicationContext();
    }

    synchronized Page query(Query query) {
        Cursor cursor = queryRows(query);
        if (cursor == null) {
            throw new UnsupportedOperationException("Photo provider returned no cursor");
        }
        try {
            ArrayList<Photo> photos = new ArrayList<Photo>();
            int count = cursor.getCount();
            int nextOffset = -1;
            if (cursor.moveToPosition(query.offset)) {
                do {
                    Photo photo = readPhoto(cursor);
                    if (!query.matches(photo)) {
                        continue;
                    }
                    if (photos.size() == query.limit) {
                        nextOffset = cursor.getPosition();
                        break;
                    }
                    photos.add(photo);
                } while (cursor.moveToNext());
            }
            return new Page(photos, count, nextOffset);
        } finally {
            cursor.close();
        }
    }

    protected Cursor queryRows(Query query) {
        if (context == null) {
            throw new UnsupportedOperationException("Camera context unavailable");
        }
        ArrayList<String> clauses = new ArrayList<String>();
        ArrayList<String> args = new ArrayList<String>();
        if (query.from != null) {
            clauses.add(DATE + " >= ?");
            args.add(query.from.toString());
        }
        if (query.before != null) {
            clauses.add(DATE + " < ?");
            args.add(query.before.toString());
        }
        String selection = null;
        if (!clauses.isEmpty()) {
            selection = clauses.get(0);
            if (clauses.size() == 2) {
                selection += " AND " + clauses.get(1);
            }
        }
        try {
            return context.getContentResolver().query(AvindexStore.Images.Media.EXTERNAL_CONTENT_URI,
                    null, selection, args.isEmpty() ? null : args.toArray(new String[args.size()]), DATE + " DESC");
        } catch (IllegalArgumentException e) {
            if (selection == null) {
                throw e;
            }
            // Older providers may reject selection. Filtering below still uses the native catalog, not an FS walk.
            return context.getContentResolver().query(AvindexStore.Images.Media.EXTERNAL_CONTENT_URI,
                    null, null, null, DATE + " DESC");
        }
    }

    protected Cursor queryId(long id) {
        if (context == null) {
            throw new UnsupportedOperationException("Camera context unavailable");
        }
        return context.getContentResolver().query(
                ContentUris.withAppendedId(AvindexStore.Images.Media.EXTERNAL_CONTENT_URI, id),
                null, null, null, null);
    }

    protected Photo find(long id) throws FileNotFoundException {
        Cursor cursor = queryId(id);
        if (cursor == null) {
            throw new UnsupportedOperationException("Photo provider returned no cursor");
        }
        try {
            if (cursor.moveToFirst()) {
                Photo photo = readPhoto(cursor);
                if (photo.id == id) {
                    return photo;
                }
            }
            throw new FileNotFoundException("Photo not found");
        } finally {
            cursor.close();
        }
    }

    synchronized Details details(long id) throws IOException {
        Photo photo = find(id);
        AvindexContentInfo info = AvindexStore.Images.Media.getImageInfo(photo.data);
        if (info == null) {
            throw new FileNotFoundException("Photo metadata no longer available");
        }
        List<CameraFileEntry> files = resolveOriginals(Environment.getExternalStorageDirectory(),
                info.getAttribute(AvindexContentInfo.TAG_DCF_TBL_DIR_NAME),
                info.getAttribute(AvindexContentInfo.TAG_DCF_TBL_FILE_NAME), photo.jpeg, photo.raw);
        if (files.isEmpty()) {
            throw new FileNotFoundException("Original files no longer available");
        }
        return new Details(photo, files);
    }

    synchronized byte[] rendition(long id, boolean preview) throws IOException {
        Photo photo = find(id);
        byte[] bytes = null;
        if (preview) {
            try {
                bytes = loadPreview(photo.data);
            } catch (RuntimeException e) {
                // Some older platforms cannot provide a screennail; try the thumbnail instead.
            } catch (LinkageError e) {
                // Keep a thumbnail fallback when the preview method is absent.
            }
        } else {
            bytes = loadThumbnail(photo.data);
        }
        if (bytes == null || bytes.length == 0) {
            if (preview) {
                bytes = loadThumbnail(photo.data);
            }
            if (bytes == null || bytes.length == 0) {
                throw new FileNotFoundException("Rendition unavailable");
            }
        }
        if (bytes.length > 8 * 1024 * 1024 || bytes.length < 3
                || (bytes[0] & 255) != 255 || (bytes[1] & 255) != 216 || (bytes[2] & 255) != 255) {
            throw new IOException("Native rendition is not a bounded JPEG");
        }
        return bytes;
    }

    protected byte[] loadThumbnail(String data) {
        AvindexContentInfo info = AvindexStore.Images.Media.getImageInfo(data);
        return info == null ? null : info.getThumbnail();
    }

    protected byte[] loadPreview(String data) {
        return AvindexGraphics.getScreenNail(data);
    }

    static List<CameraFileEntry> resolveOriginals(File root, String folder, String filename,
                                                 boolean jpeg, boolean raw) throws IOException {
        if (root == null) {
            throw new UnsupportedOperationException("Camera storage unavailable");
        }
        if (!isSegment(folder) || !isSegment(filename)) {
            throw new IOException("Invalid native filename");
        }
        File dcim = new File(root, "DCIM").getCanonicalFile();
        File directory = new File(dcim, folder);
        int dot = filename.lastIndexOf('.');
        String base = dot < 0 ? filename : filename.substring(0, dot);
        ArrayList<CameraFileEntry> files = new ArrayList<CameraFileEntry>();
        if (jpeg) {
            String lower = filename.toLowerCase(Locale.US);
            addOriginal(files, dcim, new File(directory,
                    lower.endsWith(".jpg") || lower.endsWith(".jpeg") ? filename : base + ".JPG"), CameraFileKind.IMAGE);
        }
        if (raw) {
            addOriginal(files, dcim, new File(directory,
                    filename.toLowerCase(Locale.US).endsWith(".arw") ? filename : base + ".ARW"), CameraFileKind.RAW);
        }
        return files;
    }

    private static boolean isSegment(String value) {
        return value != null && value.length() > 0 && !".".equals(value) && !"..".equals(value)
                && value.indexOf('/') < 0 && value.indexOf('\\') < 0;
    }

    private static void addOriginal(List<CameraFileEntry> files, File dcim, File candidate,
                                    CameraFileKind kind) throws IOException {
        File file = candidate.getCanonicalFile();
        if (!file.getPath().startsWith(dcim.getPath() + File.separator)) {
            throw new IOException("Native filename outside DCIM");
        }
        if (file.isFile()) {
            files.add(new CameraFileEntry(file.getPath(), file.lastModified(), file.length(), kind));
        }
    }

    private Photo readPhoto(Cursor cursor) {
        return new Photo(cursor.getLong(cursor.getColumnIndexOrThrow("_id")),
                cursor.getString(cursor.getColumnIndexOrThrow("_data")),
                cursor.getLong(cursor.getColumnIndexOrThrow(DATE)),
                cursor.getInt(cursor.getColumnIndexOrThrow("exist_jpeg")) != 0,
                cursor.getInt(cursor.getColumnIndexOrThrow("exist_raw")) != 0);
    }

    static final class Query {
        final Long from;
        final Long before;
        final String kind;
        final int offset;
        final int limit;

        Query(Map<String, String> params) {
            from = optionalLong(params.get("captured_from"));
            before = optionalLong(params.get("captured_before"));
            if (from != null && before != null && from > before) {
                throw new IllegalArgumentException("captured_from must not exceed captured_before");
            }
            String value = params.get("kind");
            kind = value == null || value.length() == 0 ? "all" : value.toLowerCase(Locale.US);
            if (!"all".equals(kind) && !"image".equals(kind) && !"raw".equals(kind)) {
                throw new IllegalArgumentException("kind must be all, image, or raw");
            }
            offset = number(params.get("offset"), 0);
            limit = number(params.get("limit"), 100);
            if (offset < 0 || limit < 1 || limit > 500) {
                throw new IllegalArgumentException("offset must be >= 0 and limit must be 1..500");
            }
        }

        boolean matches(Photo photo) {
            return (from == null || photo.capturedAt >= from)
                    && (before == null || photo.capturedAt < before)
                    && (("all".equals(kind) && (photo.jpeg || photo.raw))
                    || ("image".equals(kind) && photo.jpeg) || ("raw".equals(kind) && photo.raw));
        }

        private static Long optionalLong(String value) {
            return value == null || value.length() == 0 ? null : Long.valueOf(value);
        }

        private static int number(String value, int fallback) {
            return value == null || value.length() == 0 ? fallback : Integer.parseInt(value);
        }
    }

    static final class Photo {
        final long id;
        final String data;
        final long capturedAt;
        final boolean jpeg;
        final boolean raw;

        Photo(long id, String data, long capturedAt, boolean jpeg, boolean raw) {
            this.id = id;
            this.data = data;
            this.capturedAt = capturedAt;
            this.jpeg = jpeg;
            this.raw = raw;
        }
    }

    static final class Page {
        final List<Photo> photos;
        final int catalogCount;
        final int nextOffset;

        Page(List<Photo> photos, int catalogCount, int nextOffset) {
            this.photos = photos;
            this.catalogCount = catalogCount;
            this.nextOffset = nextOffset;
        }
    }

    static final class Details {
        final Photo photo;
        final List<CameraFileEntry> files;

        Details(Photo photo, List<CameraFileEntry> files) {
            this.photo = photo;
            this.files = files;
        }
    }
}
