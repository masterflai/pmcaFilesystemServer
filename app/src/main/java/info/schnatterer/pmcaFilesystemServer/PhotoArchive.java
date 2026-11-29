package info.schnatterer.pmcaFilesystemServer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Bounded, non-staged ZIPs using the old runtime's DEFLATED/data-descriptor mode. */
final class PhotoArchive {
    static final long MAX_BYTES = 1024L * 1024 * 1024;
    static final int MAX_FILES = 200;
    private final AtomicBoolean busy = new AtomicBoolean();

    static File original(CameraPhotoCatalog catalog, File root, long id, String kind) throws IOException {
        if (id < 0 || !("image".equals(kind) || "raw".equals(kind))) {
            throw new IllegalArgumentException("invalid original identity");
        }
        for (CameraFileEntry entry : catalog.details(id).files) {
            if (!kind.equals(entry.getKind().wireName())) continue;
            File file = new File(entry.getPath()).getCanonicalFile();
            String storage = root.getCanonicalPath() + File.separator;
            String dcim = new File(root, "DCIM").getCanonicalPath() + File.separator;
            if (!dcim.startsWith(storage) || !file.getPath().startsWith(dcim)) throw new IllegalArgumentException("outside storage DCIM");
            if (!file.isFile()) throw new java.io.FileNotFoundException("original missing");
            return file;
        }
        throw new java.io.FileNotFoundException("original missing");
    }

    static List<File> validate(CameraPhotoCatalog catalog, File root, String selection) throws IOException {
        if (selection == null || selection.length() == 0 || selection.length() > 6000) {
            throw new IllegalArgumentException("files required (up to 200 id:kind entries)");
        }
        String[] tokens = selection.split(",", -1);
        if (tokens.length > MAX_FILES) throw new IllegalArgumentException("maximum 200 files per ZIP");
        List<File> files = new ArrayList<File>();
        Set<String> seen = new HashSet<String>();
        long size = 0;
        for (String token : tokens) {
            String[] pair = token.split(":", -1);
            if (pair.length != 2) throw new IllegalArgumentException("invalid file identity");
            File file = original(catalog, root, Long.parseLong(pair[0]), pair[1]);
            if (!seen.add(file.getPath())) throw new IllegalArgumentException("duplicate file");
            size += file.length();
            if (size > MAX_BYTES) throw new IllegalArgumentException("maximum 1 GiB of originals per ZIP");
            files.add(file);
        }
        return files;
    }

    InputStream open(final List<File> files, final File root) throws IOException {
        if (!busy.compareAndSet(false, true)) return null;
        final ArchivePipe pipe = new ArchivePipe();
        final Thread writer = new Thread(new Runnable() {
            @Override public void run() {
                IOException failure = null;
                try {
                    ZipOutputStream zip = new ZipOutputStream(pipe.output);
                    try {
                        zip.setLevel(0);
                        byte[] buffer = new byte[32768];
                        String prefix = root.getCanonicalPath() + File.separator;
                        long total = 0;
                        for (File file : files) {
                            ZipEntry entry = new ZipEntry(file.getPath().substring(prefix.length()));
                            entry.setTime(file.lastModified());
                            zip.putNextEntry(entry);
                            InputStream input = new FileInputStream(file);
                            try {
                                int count;
                                while ((count = input.read(buffer)) != -1) {
                                    total += count;
                                    if (total > MAX_BYTES) throw new IOException("originals grew past ZIP limit");
                                    zip.write(buffer, 0, count);
                                }
                            } finally { input.close(); }
                            zip.closeEntry();
                        }
                    } finally { zip.close(); }
                } catch (IOException e) {
                    failure = e;
                } finally {
                    pipe.finish(failure);
                    busy.set(false);
                }
            }
        }, "photo-zip");
        writer.setDaemon(true);
        writer.start();
        return new FilterInputStream(pipe) {
            @Override public void close() throws IOException {
                try { super.close(); } finally { writer.interrupt(); }
            }
        };
    }

    /** Old Android's PipedOutputStream writes/notifies per byte, even for bulk writes. */
    static final class ArchivePipe extends InputStream {
        private final byte[] buffer = new byte[32768];
        private int start, count;
        private boolean closed, finished;
        private IOException failure;

        final OutputStream output = new OutputStream() {
            @Override public void write(int value) throws IOException {
                write(new byte[] {(byte) value}, 0, 1);
            }

            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                checkBounds(bytes, offset, length);
                synchronized (ArchivePipe.this) {
                    while (length > 0) {
                        while (count == buffer.length && !closed) await();
                        if (closed) throw new IOException("ZIP download closed");
                        int end = (start + count) % buffer.length;
                        int size = Math.min(length, Math.min(buffer.length - count, buffer.length - end));
                        System.arraycopy(bytes, offset, buffer, end, size);
                        count += size;
                        offset += size;
                        length -= size;
                        ArchivePipe.this.notifyAll();
                    }
                }
            }
        };

        @Override public synchronized int read() throws IOException {
            if (!awaitData()) return -1;
            int value = buffer[start] & 255;
            consumed(1);
            return value;
        }

        @Override public synchronized int read(byte[] bytes, int offset, int length) throws IOException {
            checkBounds(bytes, offset, length);
            if (length == 0) return 0;
            if (!awaitData()) return -1;
            int size = Math.min(length, Math.min(count, buffer.length - start));
            System.arraycopy(buffer, start, bytes, offset, size);
            consumed(size);
            return size;
        }

        private void consumed(int size) {
            start = (start + size) % buffer.length;
            count -= size;
            notifyAll();
        }

        private boolean awaitData() throws IOException {
            while (count == 0 && !finished && !closed) await();
            if (closed) throw new IOException("ZIP download closed");
            if (failure != null) throw failure;
            return count > 0;
        }

        private void await() throws InterruptedIOException {
            try { wait(); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("ZIP transfer interrupted");
            }
        }

        synchronized void finish(IOException error) {
            failure = error;
            finished = true;
            notifyAll();
        }

        @Override public synchronized void close() {
            closed = true;
            notifyAll();
        }

        private static void checkBounds(byte[] bytes, int offset, int length) {
            if (offset < 0 || length < 0 || offset > bytes.length - length) throw new IndexOutOfBoundsException();
        }
    }
}
