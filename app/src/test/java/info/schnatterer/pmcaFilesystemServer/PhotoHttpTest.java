package info.schnatterer.pmcaFilesystemServer;

import fi.iki.elonen.NanoHTTPD;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class PhotoHttpTest {
    private final FakeCatalog catalog = new FakeCatalog();
    private final HttpServer server = new HttpServer(catalog);

    @Test
    public void listsBoundedPhotoRecordsAndAliases() throws Exception {
        NanoHTTPD.Response response = request("GET", "/api/v1/photos.txt", "limit", "1");
        assertEquals(200, code(response));
        String text = body(response);
        assertTrue(text.contains("has_more=1 next_offset=12"));
        assertTrue(text.contains("fields=id,captured_at,jpeg,raw\n7\t1234\t1\t1\n"));
        assertEquals(1, catalog.query.limit);
        assertEquals(200, code(request("GET", "/api/v1/photos")));
    }

    @Test
    public void returnsOriginalPathsUsingExistingSyncRecordFormat() throws Exception {
        NanoHTTPD.Response response = request("GET", "/api/v1/photo.txt", "id", "7");
        assertEquals(200, code(response));
        String text = body(response);
        assertTrue(text.contains("captured_at=1234 count=2"));
        assertTrue(text.contains("/storage/sdcard0/DCIM/100MSDCF/A.ARW\t99\t20\traw\n"));
    }

    @Test
    public void servesThumbnailAndPreviewAsBinaryJpeg() throws Exception {
        NanoHTTPD.Response response = request("GET", "/api/v1/thumbnail", "id", "7");
        assertEquals(200, code(response));
        assertEquals("image/jpeg", response.getMimeType());
        assertArrayEquals(FakeCatalog.JPEG, bytes(response));
        assertFalse(catalog.preview);
        assertEquals(200, code(request("GET", "/api/v1/preview", "id", "7")));
        assertTrue(catalog.preview);
    }

    @Test
    public void validatesQueryAndMethodsBeforeNativeAccess() {
        assertEquals(400, code(request("GET", "/api/v1/photos.txt", "limit", "501")));
        assertEquals(400, code(request("GET", "/api/v1/photo.txt")));
        assertEquals(400, code(request("GET", "/api/v1/preview", "id", "-1")));
        assertEquals(400, code(request("GET", "/api/v1/thumbnail", "id", "avindex://bad")));
        assertEquals(405, code(request("POST", "/api/v1/photos.txt")));
    }

    @Test
    public void missingPhotosAndNativeFailuresHaveDistinctStatus() {
        assertEquals(404, code(request("GET", "/api/v1/photo.txt", "id", "8")));
        assertEquals(503, code(new HttpServer().serve(session("GET", "/api/v1/photos.txt"))));
        catalog.unavailable = true;
        assertEquals(503, code(request("GET", "/api/v1/photos.txt")));
    }

    @Test
    public void browsingDoesNotChangeLegacyCursorStatusOrPostContract() throws Exception {
        String before = body(request("GET", "/api/v1/cursor/status.txt"));
        request("GET", "/api/v1/photos.txt");
        assertEquals(before, body(request("GET", "/api/v1/cursor/status.txt")));
        assertEquals(405, code(request("GET", "/api/v1/cursor/create.txt")));
        assertEquals(409, code(request("GET", "/api/v1/cursor/files.txt")));
    }

    private NanoHTTPD.Response request(String method, String uri, String... params) {
        return server.serve(session(method, uri, params));
    }

    private NanoHTTPD.IHTTPSession session(final String method, final String uri, String... params) {
        final Map<String, String> values = new HashMap<String, String>();
        for (int i = 0; i < params.length; i += 2) values.put(params[i], params[i + 1]);
        return (NanoHTTPD.IHTTPSession) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {NanoHTTPD.IHTTPSession.class}, new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method called, Object[] args) {
                        if ("getUri".equals(called.getName())) return uri;
                        if ("getMethod".equals(called.getName())) return NanoHTTPD.Method.valueOf(method);
                        if ("getParms".equals(called.getName())) return values;
                        throw new AssertionError("Unexpected session call: " + called.getName());
                    }
                });
    }

    private static int code(NanoHTTPD.Response response) {
        return response.getStatus().getRequestStatus();
    }

    private static String body(NanoHTTPD.Response response) throws IOException {
        return new String(bytes(response), "UTF-8");
    }

    private static byte[] bytes(NanoHTTPD.Response response) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        InputStream input = response.getData();
        try {
            byte[] buffer = new byte[1024];
            int n;
            while ((n = input.read(buffer)) >= 0) output.write(buffer, 0, n);
        } finally {
            input.close();
        }
        return output.toByteArray();
    }

    private static final class FakeCatalog extends CameraPhotoCatalog {
        static final byte[] JPEG = {(byte) 255, (byte) 216, (byte) 255, (byte) 217};
        final Photo photo = new Photo(7, "avindex://test/7", 1234, true, true);
        Query query;
        boolean preview;
        boolean unavailable;

        FakeCatalog() {
            super(null);
        }

        @Override
        Page query(Query query) {
            if (unavailable) throw new NoClassDefFoundError("Sony API");
            this.query = query;
            return new Page(Arrays.asList(photo), 20, 12);
        }

        @Override
        Details details(long id) throws IOException {
            if (id != 7) throw new FileNotFoundException();
            return new Details(photo, Arrays.asList(
                    new CameraFileEntry("/storage/sdcard0/DCIM/100MSDCF/A.JPG", 98, 10, CameraFileKind.IMAGE),
                    new CameraFileEntry("/storage/sdcard0/DCIM/100MSDCF/A.ARW", 99, 20, CameraFileKind.RAW)));
        }

        @Override
        byte[] rendition(long id, boolean preview) throws IOException {
            if (id != 7) throw new FileNotFoundException();
            this.preview = preview;
            return JPEG;
        }
    }
}
