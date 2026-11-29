package info.schnatterer.pmcaFilesystemServer;

import fi.iki.elonen.NanoHTTPD;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipFile;

import static org.junit.Assert.*;

public class PhotoArchiveTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private final class Catalog extends CameraPhotoCatalog {
        final Map<Long, File> files = new HashMap<Long, File>();
        Catalog() { super(null); }
        @Override Details details(long id) throws IOException {
            File file = files.get(id);
            if (file == null) throw new FileNotFoundException();
            return new Details(new Photo(id, "native", 0, true, false), Arrays.asList(
                    new CameraFileEntry(file.getPath(), file.lastModified(), file.length(), CameraFileKind.IMAGE)));
        }
    }

    private File file(String path, byte[] bytes) throws IOException {
        File file = new File(temp.getRoot(), path);
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        FileOutputStream out = new FileOutputStream(file);
        try { out.write(bytes); } finally { out.close(); }
        return file;
    }

    @Test public void streamsHundredOriginalsWithSafeDuplicateBasenamesAndExactBytes() throws Exception {
        Catalog catalog = new Catalog();
        StringBuilder selection = new StringBuilder();
        for (long i = 0; i < 100; i++) {
            catalog.files.put(i, file("DCIM/F" + i + "/A.JPG", new byte[] {(byte) i, 0, 42}));
            if (i > 0) selection.append(',');
            selection.append(i).append(":image");
        }
        List<File> files = PhotoArchive.validate(catalog, temp.getRoot(), selection.toString());
        ZipInputStream zip = new ZipInputStream(new PhotoArchive().open(files, temp.getRoot()));
        try {
            for (int i = 0; i < 100; i++) {
                ZipEntry entry = zip.getNextEntry();
                assertNotNull(entry);
                assertEquals("DCIM/F" + i + "/A.JPG", entry.getName());
                assertArrayEquals(new byte[] {(byte) i, 0, 42}, bytes(zip));
                zip.closeEntry();
            }
            assertNull(zip.getNextEntry());
        } finally { zip.close(); }
    }

    @Test public void rejectsInvalidIdentitiesDuplicatesOutsideStorageAndMissingFiles() throws Exception {
        Catalog catalog = new Catalog();
        catalog.files.put(1L, file("DCIM/F/A.JPG", new byte[] {1}));
        catalog.files.put(2L, file("PRIVATE/A.JPG", new byte[] {2}));
        for (String selection : new String[] {"", "1:other", "-1:image", "abc:image", "1", "1:image,", "1:image,1:image", "2:image"}) {
            try { PhotoArchive.validate(catalog, temp.getRoot(), selection); fail(selection); }
            catch (IllegalArgumentException expected) { }
        }
        try { PhotoArchive.validate(catalog, temp.getRoot(), "3:image"); fail(); }
        catch (FileNotFoundException expected) { }
        StringBuilder tooMany = new StringBuilder();
        for (int i = 0; i <= PhotoArchive.MAX_FILES; i++) tooMany.append(i == 0 ? "" : ",").append("1:image");
        try { PhotoArchive.validate(catalog, temp.getRoot(), tooMany.toString()); fail(); }
        catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("200")); }
    }

    @Test(timeout = 10000) public void largeOriginalSurvivesRepeatedBufferWrapsAndCrcValidation() throws Exception {
        byte[] original = new byte[1024 * 1024 + 173];
        new Random(17).nextBytes(original);
        File file = file("DCIM/F/A.JPG", original);
        ZipInputStream zip = new ZipInputStream(new PhotoArchive().open(Arrays.asList(file), temp.getRoot()));
        try {
            assertEquals("DCIM/F/A.JPG", zip.getNextEntry().getName());
            assertArrayEquals(original, bytes(zip));
            zip.closeEntry();
            assertNull(zip.getNextEntry());
        } finally { zip.close(); }
    }

    @Test public void enforcesByteLimitBeforeStreamingWithoutReadingFullFiles() throws Exception {
        Catalog catalog = new Catalog();
        File file = file("DCIM/F/A.JPG", new byte[0]);
        RandomAccessFile sparse = new RandomAccessFile(file, "rw");
        try { sparse.setLength(PhotoArchive.MAX_BYTES); } finally { sparse.close(); }
        catalog.files.put(1L, file);
        assertEquals(1, PhotoArchive.validate(catalog, temp.getRoot(), "1:image").size());
        sparse = new RandomAccessFile(file, "rw");
        try { sparse.setLength(PhotoArchive.MAX_BYTES + 1); } finally { sparse.close(); }
        try { PhotoArchive.validate(catalog, temp.getRoot(), "1:image"); fail(); }
        catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("GiB")); }
    }

    @Test public void disconnectReleasesWriterAndBusyGuard() throws Exception {
        File file = file("DCIM/F/A.JPG", new byte[1024 * 1024]);
        PhotoArchive archive = new PhotoArchive();
        InputStream stream = archive.open(Arrays.asList(file), temp.getRoot());
        assertNotNull(stream);
        assertNull(archive.open(Arrays.asList(file), temp.getRoot()));
        stream.close();
        // Join the producer, rather than sleeping or leaving a background writer in the test.
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if ("photo-zip".equals(thread.getName())) thread.join(5000);
        }
        stream = archive.open(Arrays.asList(file), temp.getRoot());
        assertNotNull(stream);
        stream.close();
    }

    @Test public void missingFileAfterValidationInterruptsStream() throws Exception {
        Catalog catalog = new Catalog();
        File file = file("DCIM/F/A.JPG", new byte[] {1, 2});
        catalog.files.put(1L, file);
        List<File> files = PhotoArchive.validate(catalog, temp.getRoot(), "1:image");
        assertTrue(file.delete());
        InputStream stream = new PhotoArchive().open(files, temp.getRoot());
        try { bytes(stream); fail("must not complete a ZIP with missing data"); }
        catch (IOException expected) { }
        finally { stream.close(); }
    }

    @Test public void realHttpZipHasCentralDirectoryAndDoesNotTouchSyncCursor() throws Exception {
        final Catalog catalog = new Catalog();
        catalog.files.put(1L, file("DCIM/F/A.JPG", new byte[] {3, 4, 5}));
        final HttpServer routes = new HttpServer(catalog) {
            @Override protected File storageRoot() { return temp.getRoot(); }
        };
        NanoHTTPD transport = new NanoHTTPD("127.0.0.1", 0) {
            @Override public Response serve(IHTTPSession session) { return routes.serve(session); }
        };
        byte[] before = bytesAndClose(routes.serve(session("GET", "/api/v1/cursor/status.txt", null)));
        transport.start();
        try {
            HttpURLConnection connection = (HttpURLConnection) new URL("http://127.0.0.1:" + transport.getListeningPort()
                    + "/api/v1/photos.zip?files=1%3Aimage").openConnection();
            connection.setReadTimeout(5000);
            assertEquals(200, connection.getResponseCode());
            assertEquals("chunked", connection.getHeaderField("Transfer-Encoding"));
            File zipFile = temp.newFile("download.zip");
            InputStream input = connection.getInputStream();
            FileOutputStream output = new FileOutputStream(zipFile);
            try { output.write(bytes(input)); } finally { input.close(); output.close(); connection.disconnect(); }
            ZipFile zip = new ZipFile(zipFile);
            try {
                assertEquals(1, zip.size());
                input = zip.getInputStream(zip.getEntry("DCIM/F/A.JPG"));
                try { assertArrayEquals(new byte[] {3, 4, 5}, bytes(input)); } finally { input.close(); }
            } finally { zip.close(); }
            assertArrayEquals(before, bytesAndClose(routes.serve(session("GET", "/api/v1/cursor/status.txt", null))));
        } finally { transport.stop(); }
    }

    @Test public void httpAssetsOriginalsArchivesAndErrors() throws Exception {
        final Catalog catalog = new Catalog();
        catalog.files.put(1L, file("DCIM/F/A.JPG", new byte[] {3, 4, 5}));
        HttpServer server = new HttpServer(catalog) {
            @Override protected File storageRoot() { return temp.getRoot(); }
            @Override protected InputStream openAsset(String name) throws IOException {
                return new FileInputStream(new File("src/main/assets", name));
            }
        };
        NanoHTTPD.Response response = server.serve(session("GET", "/", null));
        assertEquals(200, code(response));
        assertTrue(new String(bytesAndClose(response), "UTF-8").contains("viewport"));
        for (String path : new String[] {"/gallery.js", "/gallery.css"}) {
            response = server.serve(session("GET", path, null));
            assertEquals(200, code(response)); bytesAndClose(response);
        }
        Map<String, String> params = new HashMap<String, String>();
        params.put("id", "1"); params.put("kind", "image");
        response = server.serve(session("GET", "/api/v1/original", params));
        assertEquals(200, code(response));
        assertEquals("attachment; filename=\"A.JPG\"", response.getHeader("Content-Disposition"));
        assertArrayEquals(new byte[] {3, 4, 5}, bytesAndClose(response));
        params.put("files", "1:image");
        response = server.serve(session("GET", "/api/v1/photos.zip", params));
        assertEquals(200, code(response)); assertEquals("application/zip", response.getMimeType());
        assertTrue(bytesAndClose(response).length > 3);
        assertEquals(405, code(server.serve(session("POST", "/api/v1/photos.zip", params))));
        assertEquals(400, code(server.serve(session("GET", "/api/v1/photos.zip", null))));
        assertEquals(400, code(server.serve(session("GET", "/api/v1/original", null))));
        params.put("files", "2:image");
        assertEquals(404, code(server.serve(session("GET", "/api/v1/photos.zip", params))));
        catalog.files.put(2L, file("DCIM/F/B.JPG", new byte[1024 * 1024]));
        NanoHTTPD.Response streaming = server.serve(session("GET", "/api/v1/photos.zip", params));
        assertEquals(200, code(streaming));
        try {
            assertEquals(409, code(server.serve(session("GET", "/api/v1/photos.zip", params))));
            assertEquals(405, code(server.serve(session("HEAD", "/api/v1/photos.zip", params))));
        } finally { streaming.getData().close(); }
    }

    private NanoHTTPD.IHTTPSession session(final String method, final String path, final Map<String, String> params) {
        return (NanoHTTPD.IHTTPSession) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {NanoHTTPD.IHTTPSession.class}, new InvocationHandler() {
                    @Override public Object invoke(Object proxy, Method called, Object[] args) {
                        if ("getUri".equals(called.getName())) return path;
                        if ("getMethod".equals(called.getName())) return NanoHTTPD.Method.valueOf(method);
                        if ("getParms".equals(called.getName())) return params == null ? new HashMap<String, String>() : params;
                        throw new AssertionError(called.getName());
                    }
                });
    }
    private int code(NanoHTTPD.Response response) { return response.getStatus().getRequestStatus(); }
    private byte[] bytesAndClose(NanoHTTPD.Response response) throws IOException {
        try { return bytes(response.getData()); } finally { response.getData().close(); }
    }
    private byte[] bytes(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024]; int n;
        while ((n = input.read(buffer)) != -1) output.write(buffer, 0, n);
        return output.toByteArray();
    }
}
