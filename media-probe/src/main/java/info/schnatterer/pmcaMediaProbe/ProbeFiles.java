package info.schnatterer.pmcaMediaProbe;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

final class ProbeFiles {
    // Sony's storage layer may reject long/mixed-case names even on a FAT card.
    static final String DIRECTORY_NAME = "PMCAPROB";
    static final String REPORT_NAME = "REPORT.TXT";

    private ProbeFiles() {
    }

    static File createRunDirectory(File root) throws IOException {
        File parent = new File(root, DIRECTORY_NAME);
        if (!parent.isDirectory() && !parent.mkdir() && !parent.isDirectory()) {
            throw directoryError(parent);
        }
        for (int number = 1; number <= 99999; number++) {
            File directory = new File(parent, String.format(Locale.US, "RUN%05d", number));
            if (directory.exists()) {
                continue;
            }
            if (directory.mkdir()) {
                return directory;
            }
            if (!directory.exists()) {
                throw directoryError(directory);
            }
        }
        throw new IOException("No unused report directory under " + parent);
    }

    static String imageName(String kind, int number) {
        return String.format(Locale.US, "%s%07d.JPG", "thumbnail".equals(kind) ? "T" : "P", number);
    }

    private static IOException directoryError(File directory) {
        File parent = directory.getParentFile();
        return new IOException("Cannot create report directory: " + directory
                + " exists=" + directory.exists() + " is_file=" + directory.isFile()
                + " parent_is_directory=" + parent.isDirectory() + " parent_can_write=" + parent.canWrite());
    }
}
