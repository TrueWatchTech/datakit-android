package com.ft.sdk.sessionreplay.internal.storage;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ft.sdk.sessionreplay.SessionReplayTrackingConsent;
import com.ft.sdk.sessionreplay.internal.storage.ConsentAwareStorage.Session;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ReplayCacheAccessTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder(
            InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());

    // Exercise Android's real lstat errno for the three absent paths.
    @Test public void unlistableCacheWithOnlyOnePendingDirectoryCanRecover() throws Exception {
        File root = temporary.newFolder();
        File pending = new File(root, "sessionReplayPending");
        assertTrue(pending.mkdir());
        File stale = new File(pending, "123");
        assertTrue(stale.createNewFile());
        Session owner = new Session();
        assertTrue(root.setReadable(false, false));
        try {
            assertNull(root.list());
            assertTrue(root.canExecute());
            owner.start(root);
            owner.executor().submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertTrue(owner.canUpload());
            assertTrue(owner.canMigrate());
            assertFalse(stale.exists());
            assertFalse(owner.granted(false).exists());

            // Revocation must also work when all pending paths are already absent.
            owner.setConsent(SessionReplayTrackingConsent.NOT_GRANTED);
            owner.setConsent(SessionReplayTrackingConsent.GRANTED);
            owner.executor().submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertTrue(owner.canMigrate());
        } finally {
            owner.close();
            assertTrue(root.setReadable(true));
        }
    }
}
