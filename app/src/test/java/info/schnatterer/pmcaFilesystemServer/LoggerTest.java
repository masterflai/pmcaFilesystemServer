package info.schnatterer.pmcaFilesystemServer;

import org.junit.Test;

import java.io.File;

import static org.junit.Assert.*;

public class LoggerTest {
    @Test
    public void crashLogUsesCameraCompatibleShortNames() {
        File root = new File("/storage/sdcard0");
        File log = Logger.getFile(root);
        assertEquals(root, log.getParentFile().getParentFile());
        assertTrue(log.getParentFile().getName().matches("[A-Z0-9]{1,8}"));
        assertTrue(log.getName().matches("[A-Z0-9]{1,8}\\.[A-Z0-9]{1,3}"));
        assertEquals("PMCAFS", log.getParentFile().getName());
    }

    @Test
    public void respectsTheActualExternalStorageRoot() {
        File root = new File("/mnt/sdcard");
        assertEquals(new File(root, "PMCAFS/LOG.TXT"), Logger.getFile(root));
    }
}
