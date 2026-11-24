package info.schnatterer.pmcaMediaProbe;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;

import static org.junit.Assert.*;

public class ProbeFilesTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void outputDirectoryComponentsUseUppercaseEightCharacterNames() throws Exception {
        File directory = ProbeFiles.createRunDirectory(temporary.getRoot());
        assertTrue(directory.isDirectory());
        assertShortDirectory(directory.getParentFile().getName());
        assertShortDirectory(directory.getName());
    }

    @Test
    public void reportAndAllRenditionsUseUppercaseEightDotThreeNames() {
        assertShortFile(ProbeFiles.REPORT_NAME);
        for (int number = 1; number <= 24; number++) {
            assertShortFile(ProbeFiles.imageName("thumbnail", number));
            assertShortFile(ProbeFiles.imageName("preview", number));
            assertNotEquals(ProbeFiles.imageName("thumbnail", number), ProbeFiles.imageName("preview", number));
        }
    }

    @Test
    public void repeatedRunsKeepExistingReportsAndSkipOccupiedNames() throws Exception {
        File first = ProbeFiles.createRunDirectory(temporary.getRoot());
        assertEquals("RUN00001", first.getName());
        File report = new File(first, ProbeFiles.REPORT_NAME);
        FileOutputStream output = new FileOutputStream(report);
        output.write(42);
        output.close();
        File occupied = new File(first.getParentFile(), "RUN00002");
        assertTrue(occupied.createNewFile());

        File next = ProbeFiles.createRunDirectory(temporary.getRoot());
        assertEquals("RUN00003", next.getName());
        assertEquals(1, report.length());
        assertTrue(occupied.isFile());
    }

    @Test
    public void reportsBlockingFileWithoutDeletingIt() throws Exception {
        File blocker = temporary.newFile(ProbeFiles.DIRECTORY_NAME);
        try {
            ProbeFiles.createRunDirectory(temporary.getRoot());
            fail("A file must not be treated as the output directory");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("is_file=true"));
        }
        assertTrue(blocker.isFile());
    }

    @Test
    public void outputNamesDoNotDependOnDeviceLocale() throws Exception {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("ar"));
            assertEquals("RUN00001", ProbeFiles.createRunDirectory(temporary.getRoot()).getName());
            assertEquals("T0000001.JPG", ProbeFiles.imageName("thumbnail", 1));
            assertEquals("P0000024.JPG", ProbeFiles.imageName("preview", 24));
        } finally {
            Locale.setDefault(previous);
        }
    }

    private void assertShortDirectory(String name) {
        assertTrue("Not an uppercase 8-character directory: " + name, name.matches("[A-Z0-9]{1,8}"));
    }

    private void assertShortFile(String name) {
        assertTrue("Not an uppercase 8.3 filename: " + name, name.matches("[A-Z0-9]{1,8}\\.[A-Z0-9]{1,3}"));
    }
}
