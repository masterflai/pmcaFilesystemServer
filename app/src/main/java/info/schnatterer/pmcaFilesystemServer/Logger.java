package info.schnatterer.pmcaFilesystemServer;

import android.os.Environment;
import android.util.Log;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class Logger {

    public static final String DATE_PATTERN = "yyyy-MM-dd'T'HH:mm:ss.SSS";

    public static File getFile() {
        return getFile(Environment.getExternalStorageDirectory());
    }

    static File getFile(File root) {
        // Keep camera-created path components uppercase and 8.3-compatible.
        return new File(root, "PMCAFS/LOG.TXT");
    }

    protected static void log(String msg) {
        try {
            getFile().getParentFile().mkdirs();
            BufferedWriter writer = new BufferedWriter(new FileWriter(getFile(), true));
            SimpleDateFormat sdf = new SimpleDateFormat(DATE_PATTERN, Locale.US);
            writer.append(sdf.format(new Date()));
            writer.append(" ");
            writer.append(msg);
            writer.newLine();
            writer.close();
        } catch (IOException e) {
            Log.e("pmcaFilesystemServer", "Error writing log", e);
        }
    }
    protected static void log(String type, String msg) { log("[" + type + "] " + msg); }

    public static void info(String msg) { log("INFO", msg); }
    public static void error(String msg) {
        // The uncaught-exception handler exits immediately; preserve the cause even if the SD write fails.
        Log.e("pmcaFilesystemServer", msg);
        log("ERROR", msg);
    }
}
