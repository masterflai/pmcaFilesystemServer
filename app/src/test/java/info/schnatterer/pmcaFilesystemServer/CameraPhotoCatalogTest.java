package info.schnatterer.pmcaFilesystemServer;

import android.database.Cursor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class CameraPhotoCatalogTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void captureRangeIsInclusiveStartExclusiveEnd() {
        CameraPhotoCatalog.Query query = query("captured_from", "200", "captured_before", "300");
        assertTrue(query.matches(photo(1, 200, true, false)));
        assertFalse(query.matches(photo(2, 300, true, false)));
        assertFalse(query.matches(photo(3, 199, true, false)));
        assertFalse(query("captured_from", "200", "captured_before", "200").matches(photo(1, 200, true, false)));
    }

    @Test
    public void rejectsMalformedAndUnboundedPageRequests() {
        String[][] invalid = {{"kind", "video"}, {"offset", "-1"}, {"limit", "501"}, {"limit", "0"},
                {"limit", "x"}, {"captured_from", "bad"}, {"captured_from", "301", "captured_before", "300"}};
        for (String[] params : invalid) {
            try {
                query(params);
                fail("Expected invalid query");
            } catch (IllegalArgumentException expected) {
                // Expected.
            }
        }
    }

    @Test
    public void pagingKeepsEqualDatesAndIsReplayable() {
        FakeCatalog catalog = new FakeCatalog();
        CameraPhotoCatalog.Page first = catalog.query(query("limit", "2"));
        assertEquals(2, first.photos.size());
        assertEquals(9, first.photos.get(0).id);
        assertEquals(8, first.photos.get(1).id);
        assertEquals(2, first.nextOffset);
        assertTrue(catalog.lastRows.closed);
        assertEquals(9, catalog.query(query("limit", "2")).photos.get(0).id);
        CameraPhotoCatalog.Page second = catalog.query(query("limit", "2", "offset", "2"));
        assertEquals(7, second.photos.get(0).id);
        assertEquals(6, second.photos.get(1).id);
        assertEquals(-1, second.nextOffset);
    }

    @Test
    public void kindFilteringUsesNativeOffsetsWithoutLosingRows() {
        FakeCatalog catalog = new FakeCatalog();
        CameraPhotoCatalog.Page first = catalog.query(query("limit", "1", "kind", "image"));
        assertEquals(9, first.photos.get(0).id);
        assertEquals(2, first.nextOffset);
        CameraPhotoCatalog.Page second = catalog.query(query("limit", "1", "kind", "image", "offset", "2"));
        assertEquals(7, second.photos.get(0).id);
        assertEquals(3, second.nextOffset);
        assertEquals(3, catalog.query(query("kind", "RAW")).photos.size());
    }

    @Test
    public void independentlyChecksDatesIfProviderIgnoresSelection() {
        FakeCatalog catalog = new FakeCatalog();
        CameraPhotoCatalog.Page page = catalog.query(query("captured_from", "200", "captured_before", "300"));
        assertEquals(1, page.photos.size());
        assertEquals(7, page.photos.get(0).id);
        assertEquals(-1, page.nextOffset);
        assertTrue(catalog.query(query("offset", "500")).photos.isEmpty());
    }

    @Test
    public void closesCursorWhenReadingFails() {
        FakeCatalog catalog = new FakeCatalog();
        catalog.rows[0][2] = "not-a-number";
        try {
            catalog.query(query());
            fail("Expected row read failure");
        } catch (NumberFormatException expected) {
            assertTrue(catalog.lastRows.closed);
        }
    }

    @Test
    public void itemLookupValidatesIdAndClosesCursor() throws Exception {
        FakeCatalog catalog = new FakeCatalog();
        assertEquals(9, catalog.find(9).id);
        assertTrue(catalog.lastRows.closed);
        try {
            catalog.find(123);
            fail("Wrong photo must not be returned for an item URI");
        } catch (java.io.FileNotFoundException expected) {
            assertTrue(catalog.lastRows.closed);
        }
    }

    @Test
    public void previewFallsBackWhenMissingOrMethodUnavailable() throws Exception {
        FakeCatalog catalog = new FakeCatalog();
        assertArrayEquals(catalog.thumbnail, catalog.rendition(9, true));
        catalog.missingPreviewMethod = true;
        assertArrayEquals(catalog.thumbnail, catalog.rendition(9, true));
        catalog.missingPreviewMethod = false;
        catalog.preview = new byte[] {(byte) 255, (byte) 216, (byte) 255, 2};
        assertArrayEquals(catalog.preview, catalog.rendition(9, true));
    }

    @Test
    public void missingRenditionsReturnNotFound() throws Exception {
        FakeCatalog catalog = new FakeCatalog();
        catalog.thumbnail = null;
        try {
            catalog.rendition(9, true);
            fail("Missing images accepted");
        } catch (java.io.FileNotFoundException expected) {
            assertTrue(catalog.lastRows.closed);
        }
    }

    @Test
    public void rejectsRawBytesAndOversizedRenditions() throws Exception {
        FakeCatalog catalog = new FakeCatalog();
        byte[][] invalid = {new byte[] {1, 2, 3}, new byte[8 * 1024 * 1024 + 1]};
        for (byte[] bytes : invalid) {
            catalog.thumbnail = bytes;
            try {
                catalog.rendition(9, false);
                fail("Invalid rendition accepted");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("bounded JPEG"));
            }
        }
    }

    @Test
    public void expandsPairsWithoutInventingCompanionFiles() throws Exception {
        File directory = temporary.newFolder("DCIM", "100MSDCF");
        assertTrue(new File(directory, "_DSC0001.JPG").createNewFile());
        assertTrue(new File(directory, "_DSC0001.ARW").createNewFile());
        List<CameraFileEntry> files = CameraPhotoCatalog.resolveOriginals(temporary.getRoot(), "100MSDCF",
                "_DSC0001.JPG", true, true);
        assertEquals(2, files.size());
        assertEquals(CameraFileKind.IMAGE, files.get(0).getKind());
        assertEquals(CameraFileKind.RAW, files.get(1).getKind());
        assertTrue(new File(directory, "DSC00002.ARW").createNewFile());
        files = CameraPhotoCatalog.resolveOriginals(temporary.getRoot(), "100MSDCF", "DSC00002.ARW", true, true);
        assertEquals(1, files.size());
        assertEquals(CameraFileKind.RAW, files.get(0).getKind());
    }

    @Test
    public void rejectsTraversalAndSymlinkEscape() throws Exception {
        String[] names = {"..", "../100MSDCF", "/etc", "a\\b"};
        for (String folder : names) {
            try {
                CameraPhotoCatalog.resolveOriginals(temporary.getRoot(), folder, "A.JPG", true, false);
                fail("Traversal accepted");
            } catch (IOException expected) {
                // Expected.
            }
        }
        File dcim = temporary.newFolder("DCIM");
        File outside = temporary.newFolder("OUTSIDE");
        assertTrue(new File(outside, "A.JPG").createNewFile());
        org.junit.Assume.assumeTrue(new File("/bin/ln").canExecute());
        assertEquals(0, new ProcessBuilder("/bin/ln", "-s", outside.getPath(),
                new File(dcim, "100MSDCF").getPath()).start().waitFor());
        try {
            CameraPhotoCatalog.resolveOriginals(temporary.getRoot(), "100MSDCF", "A.JPG", true, false);
            fail("Symlink escape accepted");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("outside DCIM"));
        }
    }

    static CameraPhotoCatalog.Query query(String... values) {
        Map<String, String> params = new HashMap<String, String>();
        for (int i = 0; i < values.length; i += 2) {
            params.put(values[i], values[i + 1]);
        }
        return new CameraPhotoCatalog.Query(params);
    }

    private static CameraPhotoCatalog.Photo photo(long id, long date, boolean jpeg, boolean raw) {
        return new CameraPhotoCatalog.Photo(id, "avindex://test/" + id, date, jpeg, raw);
    }

    private static final class FakeCatalog extends CameraPhotoCatalog {
        final Object[][] rows = {{9L, "avindex://test/9", 300L, 1, 1}, {8L, "avindex://test/8", 300L, 0, 1},
                {7L, "avindex://test/7", 200L, 1, 0}, {6L, "avindex://test/6", 100L, 1, 1}};
        Rows lastRows;
        byte[] thumbnail = {(byte) 255, (byte) 216, (byte) 255, 1};
        byte[] preview;
        boolean missingPreviewMethod;

        FakeCatalog() {
            super(null);
        }

        @Override
        protected Cursor queryRows(Query query) {
            lastRows = new Rows(rows);
            return lastRows.cursor();
        }

        @Override
        protected Cursor queryId(long id) {
            lastRows = new Rows(new Object[][] {rows[0]});
            return lastRows.cursor();
        }

        @Override
        protected byte[] loadThumbnail(String data) {
            return thumbnail;
        }

        @Override
        protected byte[] loadPreview(String data) {
            if (missingPreviewMethod) throw new NoSuchMethodError("preview");
            return preview;
        }
    }

    private static final class Rows implements InvocationHandler {
        final String[] columns = {"_id", "_data", "content_created_utc_date_time", "exist_jpeg", "exist_raw"};
        final Object[][] rows;
        int position = -1;
        boolean closed;

        Rows(Object[][] rows) {
            this.rows = rows;
        }

        Cursor cursor() {
            return (Cursor) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Cursor.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("close".equals(name)) {
                closed = true;
                return null;
            }
            if ("getCount".equals(name)) return rows.length;
            if ("getPosition".equals(name)) return position;
            if ("moveToPosition".equals(name)) position = (Integer) args[0];
            else if ("moveToNext".equals(name)) position++;
            else if ("moveToFirst".equals(name)) position = 0;
            if (name.startsWith("moveTo")) return position >= 0 && position < rows.length;
            if ("getColumnIndexOrThrow".equals(name)) {
                for (int i = 0; i < columns.length; i++) if (columns[i].equals(args[0])) return i;
                throw new IllegalArgumentException("Missing column");
            }
            Object value = rows[position][(Integer) args[0]];
            if ("getLong".equals(name)) return Long.parseLong(value.toString());
            if ("getInt".equals(name)) return Integer.parseInt(value.toString());
            if ("getString".equals(name)) return value.toString();
            throw new AssertionError("Unexpected cursor call: " + name);
        }
    }
}
