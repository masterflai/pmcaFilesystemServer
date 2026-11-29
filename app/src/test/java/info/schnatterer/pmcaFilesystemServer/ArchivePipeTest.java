package info.schnatterer.pmcaFilesystemServer;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class ArchivePipeTest {
    @Test(timeout = 10000) public void bulkTransfersWrapTheBoundedBufferWithoutLosingBytes() throws Exception {
        final PhotoArchive.ArchivePipe pipe = new PhotoArchive.ArchivePipe();
        final byte[] original = new byte[1024 * 1024 + 137];
        new Random(7).nextBytes(original);
        FutureTask<Void> work = new FutureTask<Void>(new Callable<Void>() {
            @Override public Void call() throws Exception {
                for (int offset = 0; offset < original.length; offset += 1021) {
                    pipe.output.write(original, offset, Math.min(1021, original.length - offset));
                }
                pipe.finish(null);
                return null;
            }
        });
        Thread writer = new Thread(work);
        writer.start();
        try {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[4093];
            int count;
            while ((count = pipe.read(buffer, 1, buffer.length - 1)) != -1) result.write(buffer, 1, count);
            assertArrayEquals(original, result.toByteArray());
            work.get(5, TimeUnit.SECONDS);
        } finally { stop(pipe, writer); }
    }

    @Test public void singleByteZeroLengthAndEofFollowInputStreamContract() throws Exception {
        PhotoArchive.ArchivePipe pipe = new PhotoArchive.ArchivePipe();
        assertEquals(0, pipe.read(new byte[1], 0, 0));
        pipe.output.write(255);
        pipe.finish(null);
        assertEquals(255, pipe.read());
        assertEquals(-1, pipe.read());
        assertEquals(-1, pipe.read(new byte[1]));
        assertEquals(0, pipe.read(new byte[1], 0, 0));
        try { pipe.read(new byte[1], 1, 1); fail(); }
        catch (IndexOutOfBoundsException expected) { }
        pipe.close();
    }

    @Test public void closingAFullBufferWakesTheBlockedWriter() throws Exception {
        final PhotoArchive.ArchivePipe pipe = new PhotoArchive.ArchivePipe();
        pipe.output.write(new byte[32768]);
        final CountDownLatch entered = new CountDownLatch(1);
        FutureTask<Void> work = new FutureTask<Void>(new Callable<Void>() {
            @Override public Void call() throws Exception {
                entered.countDown();
                try { pipe.output.write(new byte[8192]); fail("must not write past buffer capacity"); }
                catch (IOException expected) { }
                return null;
            }
        });
        Thread writer = new Thread(work);
        writer.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertFalse(work.isDone());
            pipe.close();
            work.get(5, TimeUnit.SECONDS);
            try { pipe.read(); fail(); } catch (IOException expected) { }
        } finally { stop(pipe, writer); }
    }

    @Test public void finishingAnEmptyBufferWakesTheReader() throws Exception {
        final PhotoArchive.ArchivePipe pipe = new PhotoArchive.ArchivePipe();
        FutureTask<Integer> work = new FutureTask<Integer>(new Callable<Integer>() {
            @Override public Integer call() throws Exception { return pipe.read(); }
        });
        Thread reader = new Thread(work);
        reader.start();
        try {
            pipe.finish(null);
            assertEquals(Integer.valueOf(-1), work.get(5, TimeUnit.SECONDS));
        } finally { stop(pipe, reader); }
    }

    @Test public void producerFailureIsNotReportedAsSuccessfulEof() throws Exception {
        PhotoArchive.ArchivePipe pipe = new PhotoArchive.ArchivePipe();
        pipe.output.write(new byte[] {1, 2, 3});
        IOException failure = new IOException("original read failed");
        pipe.finish(failure);
        try { pipe.read(new byte[1024]); fail(); }
        catch (IOException expected) { assertSame(failure, expected); }
        pipe.close();
    }

    @Test public void closingAnEmptyBufferWakesTheReader() throws Exception {
        final PhotoArchive.ArchivePipe pipe = new PhotoArchive.ArchivePipe();
        final CountDownLatch entered = new CountDownLatch(1);
        FutureTask<Void> work = new FutureTask<Void>(new Callable<Void>() {
            @Override public Void call() throws Exception {
                entered.countDown();
                try { pipe.read(); fail("closed input must throw"); }
                catch (IOException expected) { }
                return null;
            }
        });
        Thread reader = new Thread(work);
        reader.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            pipe.close();
            work.get(5, TimeUnit.SECONDS);
        } finally { stop(pipe, reader); }
    }

    @Test public void interruptingABlockedReaderPreservesInterruptStatus() throws Exception {
        final PhotoArchive.ArchivePipe pipe = new PhotoArchive.ArchivePipe();
        FutureTask<Void> work = new FutureTask<Void>(new Callable<Void>() {
            @Override public Void call() throws Exception {
                Thread.currentThread().interrupt();
                try { pipe.read(); fail(); }
                catch (InterruptedIOException expected) { assertTrue(Thread.currentThread().isInterrupted()); }
                return null;
            }
        });
        Thread reader = new Thread(work);
        reader.start();
        try { work.get(5, TimeUnit.SECONDS); }
        finally { stop(pipe, reader); }
    }

    private void stop(PhotoArchive.ArchivePipe pipe, Thread worker) throws Exception {
        pipe.close();
        worker.interrupt();
        worker.join(5000);
        assertFalse("transfer thread leaked", worker.isAlive());
    }
}
