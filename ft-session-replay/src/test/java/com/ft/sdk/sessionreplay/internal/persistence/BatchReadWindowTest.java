package com.ft.sdk.sessionreplay.internal.persistence;

import com.ft.sdk.sessionreplay.internal.storage.FilePersistenceConfig;
import com.ft.sdk.sessionreplay.internal.storage.MetricsDispatcher;
import com.ft.sdk.sessionreplay.internal.storage.RemovalReason;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileFilter;
import java.util.Collections;
import java.util.Set;

import static org.junit.Assert.*;

public class BatchReadWindowTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final Set<File> none = Collections.emptySet();
    private final long start = System.currentTimeMillis() - 60000;

    private static class CountingDirectory extends File {
        int calls;
        int entries;
        CountingDirectory(File root) { super(root.getAbsolutePath()); }
        @Override public File[] listFiles(FileFilter filter) {
            File[] files = super.listFiles(filter);
            calls++;
            entries += files.length;
            return files;
        }
    }

    private File file(File root, long offset) throws Exception {
        File result = new File(root, Long.toString(start + offset));
        assertTrue(result.createNewFile());
        return result;
    }

    private BatchFileOrchestrator orchestrator(File root) {
        return new BatchFileOrchestrator(root, new FilePersistenceConfig(), new NoOpInternalLogger(),
                new MetricsDispatcher() {
                    @Override public void sendBatchDeletedMetric(File file, RemovalReason reason) {}
                    @Override public void sendBatchClosedMetric(File file, BatchClosedMetadata metadata) {}
                });
    }

    @Test public void tenBatchJobsRetainOnlyOldestNamesAndEnumerateOncePerJob() throws Exception {
        CountingDirectory root = new CountingDirectory(temporary.newFolder());
        for (int i = 255; i >= 0; i--) file(root, i);
        BatchFileOrchestrator reader = orchestrator(root);
        int limit = BatchProcessingLevel.MEDIUM.getMaxBatchesPerUploadJob();
        for (int first = 0; first < 256; first += limit) {
            BatchFileOrchestrator.ReadWindow job = new BatchFileOrchestrator.ReadWindow(limit);
            for (int j = first; j < Math.min(first + limit, 256); j++) {
                File next = reader.getReadableFile(none, job, 0);
                assertEquals(Long.toString(start + j), next.getName());
                assertTrue(next.delete());
            }
        }
        assertEquals(26, root.calls);
        assertEquals(3406, root.entries);
        assertNull(reader.getReadableFile(none));
    }

    @Test public void retryLocksMissingFilesAndGenerationChangesRecheckCandidates() throws Exception {
        File root = temporary.newFolder();
        BatchFileOrchestrator reader = orchestrator(root);
        BatchFileOrchestrator.ReadWindow job = new BatchFileOrchestrator.ReadWindow(10);
        File first = file(root, 0);
        File second = file(root, 1);
        File third = file(root, 2);
        File last = file(root, 3);
        assertEquals(first, reader.getReadableFile(none, job, 1));
        assertEquals(first, reader.getReadableFile(none, job, 1));
        assertTrue(first.delete());
        assertEquals(third, reader.getReadableFile(Collections.singleton(second), job, 1));
        assertEquals(second, reader.getReadableFile(none, job, 1));
        assertTrue(second.delete());
        assertTrue(third.delete());
        File promoted = file(root, -10);
        assertEquals(promoted, reader.getReadableFile(none, job, 1));
        assertTrue(promoted.delete());
        File another = file(root, -20);
        assertEquals(another, reader.getReadableFile(none, job, 2));
        assertTrue(another.delete());
        assertEquals(last, reader.getReadableFile(none, job, 2));
    }

    @Test public void singleReadExcludesRecentAndLockedFilesAndDeletesExpiredMetadata() throws Exception {
        File root = temporary.newFolder();
        BatchFileOrchestrator reader = orchestrator(root);
        File expired = file(root, -FilePersistenceConfig.OLD_FILE_THRESHOLD);
        File metadata = reader.getMetadataFile(expired);
        assertTrue(metadata.createNewFile());
        File locked = file(root, 1);
        File valid = file(root, 2);
        File future = file(root, 90000);
        assertEquals(valid, reader.getReadableFile(Collections.singleton(locked)));
        assertFalse(expired.exists());
        assertFalse(metadata.exists());
        assertTrue(future.exists());
        assertTrue(locked.exists());
        assertEquals(locked, reader.getReadableFile(none));
    }
}
