package info.schnatterer.pmcaMediaProbe;

import android.content.Context;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;

import com.github.ma1co.openmemories.framework.DeviceInfo;
import com.sony.scalar.graphics.AvindexGraphics;
import com.sony.scalar.media.AvindexContentInfo;
import com.sony.scalar.provider.AvindexStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

final class NativeMediaProbe {
    interface Listener {
        void onMessage(String message);
    }

    private static final String DATE = "content_created_utc_date_time";
    private static final int MAX_ROWS = 5000;
    private static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;
    private final Context context;
    private final Listener listener;
    private PrintWriter report;
    private File directory;
    private int imageNumber;

    NativeMediaProbe(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    void run() {
        try {
            File root = Environment.getExternalStorageDirectory();
            if (root == null || !Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
                throw new IOException("Insert a writable SD card first");
            }
            log("Storage: " + root + " is_directory=" + root.isDirectory() + " can_write=" + root.canWrite());
            directory = ProbeFiles.createRunDirectory(root);
            report = new PrintWriter(new File(directory, ProbeFiles.REPORT_NAME), "UTF-8");
            log("PMCA Media Probe " + BuildConfig.VERSION_NAME);
            log("Report: " + new File(directory, ProbeFiles.REPORT_NAME));
            log("Reads only: catalog and original media. Writes only: this report folder.");
            log("No serial number collected. Paths, filenames and image dates are included.");
            log("Rows limited to " + MAX_ROWS + "; samples limited to 3 per JPEG/RAW/pair/unknown category.");
            deviceInfo();
            checkCancelled();
            log("BEGIN Images.Media.EXTERNAL_CONTENT_URI");
            Uri uri = AvindexStore.Images.Media.EXTERNAL_CONTENT_URI;
            log("image_uri=" + uri);
            ArrayList<Sample> samples = inspectImages(uri);
            if (!samples.isEmpty()) {
                rangeQueries(uri, samples);
            }
            for (Sample sample : samples) {
                checkCancelled();
                inspectSample(sample);
            }
            videoQuery();
            log("DONE. Share " + ProbeFiles.REPORT_NAME + " first; rendition JPEGs contain your pictures.");
        } catch (InterruptedException e) {
            log("CANCELLED. Partial report retained.");
        } catch (Throwable e) {
            failure("probe", e);
        } finally {
            if (report != null) {
                report.close();
                report = null;
            }
        }
    }

    private void deviceInfo() {
        log("android=" + Build.VERSION.RELEASE + " sdk=" + Build.VERSION.SDK_INT);
        log("timezone=" + TimeZone.getDefault().getID());
        log("run_time=" + new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(new Date()));
        try {
            log("BEGIN DeviceInfo");
            DeviceInfo info = DeviceInfo.getInstance();
            log("model=" + info.getModel() + " firmware=" + info.getFirmwareVersion());
            log("sony_camera=" + info.isCamera() + " hardware_revision=" + info.getHardwareVersion()
                    + " api_revision=" + info.getApiVersion());
        } catch (Throwable e) {
            failure("DeviceInfo", e);
        }
    }

    private ArrayList<Sample> inspectImages(Uri uri) throws InterruptedException {
        ArrayList<Sample> samples = new ArrayList<Sample>();
        Map<String, Integer> categoryCounts = new HashMap<String, Integer>();
        Cursor cursor = null;
        try {
            log("BEGIN image query: newest-first; no selection");
            long start = SystemClock.elapsedRealtime();
            boolean ordered = true;
            try {
                cursor = context.getContentResolver().query(uri, null, null, null, DATE + " DESC");
            } catch (Throwable e) {
                failure("newest-first query", e);
                ordered = false;
                log("BEGIN fallback image query: default order; no selection");
                cursor = context.getContentResolver().query(uri, null, null, null, null);
            }
            if (cursor == null) {
                log("FAIL image query: null cursor");
                return samples;
            }
            log("columns=" + Arrays.toString(cursor.getColumnNames()));
            log("catalog_count=" + cursor.getCount() + " query_ms=" + elapsed(start));
            int visited = 0;
            int orderErrors = 0;
            int missingDates = 0;
            String previous = null;
            while (visited < MAX_ROWS && cursor.moveToNext()) {
                checkCancelled();
                visited++;
                String date = value(cursor, DATE);
                if (date.length() == 0) {
                    missingDates++;
                } else {
                    if (ordered && previous != null && ProbeChecks.compareDates(previous, date) < 0) {
                        orderErrors++;
                    }
                    previous = date;
                }
                String category = ProbeChecks.category(value(cursor, "exist_jpeg"), value(cursor, "exist_raw"));
                Integer count = categoryCounts.get(category);
                int n = count == null ? 0 : count;
                categoryCounts.put(category, n + 1);
                if (n < 3) {
                    Sample sample = new Sample(value(cursor, "_id"), value(cursor, "_data"), date, category);
                    samples.add(sample);
                    log("sample id=" + sample.id + " category=" + category + " data=" + sample.data
                            + " raw_date=" + date
                            + " jpeg=" + value(cursor, "exist_jpeg") + " raw=" + value(cursor, "exist_raw")
                            + " local_date=" + value(cursor, "content_created_local_date_time"));
                }
            }
            log("visited=" + visited + " categories=" + categoryCounts + " order_errors=" + orderErrors
                    + " order_checked=" + ordered + " missing_dates=" + missingDates + " total_ms=" + elapsed(start)
                    + " complete=" + (visited == cursor.getCount()));
        } catch (InterruptedException e) {
            throw e;
        } catch (Throwable e) {
            failure("image query", e);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return samples;
    }

    private void rangeQueries(Uri uri, ArrayList<Sample> samples) throws InterruptedException {
        String lower = null;
        String upper = null;
        for (Sample sample : samples) {
            if (sample.date.length() > 0) {
                if (lower == null || ProbeChecks.compareDates(sample.date, lower) < 0) {
                    lower = sample.date;
                }
                if (upper == null || ProbeChecks.compareDates(sample.date, upper) > 0) {
                    upper = sample.date;
                }
            }
        }
        if (lower == null) {
            log("SKIP range queries: no native date value; do not guess timestamp units");
            return;
        }
        queryRange(uri, "known-match inclusive range", DATE + " >= ? AND " + DATE + " <= ?",
                lower, upper, false, samples);
        queryRange(uri, "empty half-open range", DATE + " >= ? AND " + DATE + " < ?",
                upper, upper, true, samples);
    }

    private void queryRange(Uri uri, String label, String selection, String lower, String upper,
                            boolean expectEmpty, ArrayList<Sample> samples) throws InterruptedException {
        Cursor cursor = null;
        try {
            checkCancelled();
            log("BEGIN " + label + " selection=" + selection + " args=[" + lower + ", " + upper + "]");
            long start = SystemClock.elapsedRealtime();
            cursor = context.getContentResolver().query(uri, new String[] {"_id", DATE},
                    selection, new String[] {lower, upper}, DATE + " DESC");
            if (cursor == null) {
                log("FAIL " + label + ": null cursor");
                return;
            }
            int count = cursor.getCount();
            int visited = 0;
            int violations = 0;
            Set<String> missingIds = new HashSet<String>();
            if (!expectEmpty) {
                for (Sample sample : samples) {
                    if (sample.date.length() > 0) {
                        missingIds.add(sample.id);
                    }
                }
            }
            while (visited < MAX_ROWS && cursor.moveToNext()) {
                checkCancelled();
                visited++;
                String date = value(cursor, DATE);
                missingIds.remove(value(cursor, "_id"));
                if (expectEmpty || date.length() == 0 || !ProbeChecks.inRange(date, lower, upper)) {
                    violations++;
                }
            }
            boolean valid = expectEmpty ? count == 0
                    : count > 0 && violations == 0 && visited == count && missingIds.isEmpty();
            log((valid ? "PASS " : "FAIL/INCOMPLETE ") + label + " count=" + count
                    + " visited=" + visited + " violations=" + violations + " missing_sample_ids=" + missingIds
                    + " ms=" + elapsed(start));
        } catch (InterruptedException e) {
            throw e;
        } catch (Throwable e) {
            failure(label, e);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private void inspectSample(Sample sample) throws InterruptedException {
        log("BEGIN sample id=" + sample.id + " category=" + sample.category);
        checkFile(sample.data);
        try {
            checkCancelled();
            log("BEGIN getImageInfo(path)");
            long start = SystemClock.elapsedRealtime();
            AvindexContentInfo info = AvindexStore.Images.Media.getImageInfo(sample.data);
            log("getImageInfo_ms=" + elapsed(start));
            String name = info.getAttribute(AvindexContentInfo.TAG_DCF_TBL_FILE_NAME);
            String folder = info.getAttribute(AvindexContentInfo.TAG_DCF_TBL_DIR_NAME);
            log("native_filename=" + name + " native_folder=" + folder
                    + " taken_date=" + info.getAttribute(AvindexContentInfo.TAG_DATETIME));
            if (name != null && folder != null) {
                File file = new File(new File(new File(Environment.getExternalStorageDirectory(), "DCIM"), folder), name);
                checkFile(file.getPath());
                String base = file.getName();
                int dot = base.lastIndexOf('.');
                if (dot >= 0) {
                    base = base.substring(0, dot);
                }
                checkFile(new File(file.getParentFile(), base + ".JPG").getPath());
                checkFile(new File(file.getParentFile(), base + ".ARW").getPath());
            }
            checkCancelled();
            log("BEGIN getThumbnail()");
            start = SystemClock.elapsedRealtime();
            byte[] thumbnail = info.getThumbnail();
            saveImage(sample, "thumbnail", thumbnail, elapsed(start));
        } catch (InterruptedException e) {
            throw e;
        } catch (Throwable e) {
            failure("image info/thumbnail id=" + sample.id, e);
        }
        try {
            checkCancelled();
            log("BEGIN AvindexGraphics.getScreenNail(path)");
            long start = SystemClock.elapsedRealtime();
            byte[] preview = AvindexGraphics.getScreenNail(sample.data);
            saveImage(sample, "preview", preview, elapsed(start));
        } catch (InterruptedException e) {
            throw e;
        } catch (Throwable e) {
            failure("preview id=" + sample.id, e);
        }
    }

    private void saveImage(Sample sample, String kind, byte[] bytes, long millis) throws IOException {
        if (bytes == null || bytes.length == 0) {
            log("UNAVAILABLE " + kind + " id=" + sample.id + " ms=" + millis);
            return;
        }
        if (bytes.length > MAX_IMAGE_BYTES) {
            log("FAIL " + kind + ": unexpected size=" + bytes.length + "; not saving");
            return;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        boolean jpeg = bytes.length >= 2 && (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216;
        if (!jpeg || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            log("FAIL " + kind + ": invalid JPEG bytes=" + bytes.length + " ms=" + millis);
            return;
        }
        File file = new File(directory, ProbeFiles.imageName(kind, ++imageNumber));
        FileOutputStream output = new FileOutputStream(file);
        try {
            output.write(bytes);
        } finally {
            output.close();
        }
        log("PASS " + kind + " id=" + sample.id + " bytes=" + bytes.length
                + " dimensions=" + bounds.outWidth + "x" + bounds.outHeight + " ms=" + millis
                + " saved=" + file.getName());
    }

    private void videoQuery() throws InterruptedException {
        Cursor cursor = null;
        try {
            checkCancelled();
            log("BEGIN optional Video.Media catalog query");
            Class<?> media = Class.forName("com.sony.scalar.provider.AvindexStore$Video$Media");
            Uri uri = (Uri) media.getField("EXTERNAL_CONTENT_URI").get(null);
            cursor = context.getContentResolver().query(uri, null, null, null, null);
            if (cursor == null) {
                log("UNAVAILABLE video query: null cursor");
            } else {
                log("video_uri=" + uri + " count=" + cursor.getCount()
                        + " columns=" + Arrays.toString(cursor.getColumnNames()));
                int shown = 0;
                while (shown < 3 && cursor.moveToNext()) {
                    log("video id=" + value(cursor, "_id") + " data=" + value(cursor, "_data"));
                    shown++;
                }
            }
        } catch (InterruptedException e) {
            throw e;
        } catch (Throwable e) {
            failure("optional video query", e);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private void checkFile(String path) {
        File file = new File(path);
        log("file path=" + path + " exists=" + file.isFile() + " bytes=" + file.length()
                + " mtime_ms=" + file.lastModified());
    }

    private String value(Cursor cursor, String column) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? "" : cursor.getString(index);
    }

    private long elapsed(long start) {
        return SystemClock.elapsedRealtime() - start;
    }

    private void checkCancelled() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
    }

    private void failure(String step, Throwable e) {
        log("ERROR " + step + ": " + e.getClass().getName() + ": " + e.getMessage());
        if (report != null) {
            e.printStackTrace(report);
            report.flush();
        }
    }

    private void log(String message) {
        if (report != null) {
            report.println(message);
            report.flush();
        }
        listener.onMessage(message);
    }

    private static final class Sample {
        final String id;
        final String data;
        final String date;
        final String category;

        Sample(String id, String data, String date, String category) {
            this.id = id;
            this.data = data;
            this.date = date;
            this.category = category;
        }
    }
}
