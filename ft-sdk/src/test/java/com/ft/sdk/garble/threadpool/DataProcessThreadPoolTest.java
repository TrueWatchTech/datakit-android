package com.ft.sdk.garble.threadpool;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 28)
public class DataProcessThreadPoolTest {
    private final DataProcessThreadPool pool = DataProcessThreadPool.get();
    private final ArrayDeque<Runnable> workers = new ArrayDeque<>();
    private final List<String> writes = new ArrayList<>();
    private ThreadPoolExecutor previous;
    private boolean reject;

    @Before public void setUp() {
        previous = pool.getExecutor();
        pool.executor = manualExecutor();
    }

    private ThreadPoolExecutor manualExecutor() {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>()) {
            @Override public void execute(Runnable task) {
                if (reject) throw new RejectedExecutionException();
                workers.addLast(task);
            }
        };
    }

    @After public void tearDown() {
        pool.shutDown();
        pool.executor = previous;
    }

    @Test public void differentViewsCanFinishIndependentlyAndEachViewKeepsSubmissionOrder() {
        pool.executeViewWrite("a", () -> {
            writes.add("active");
            pool.executeViewWrite("a", () -> writes.add("closed"));
        });
        pool.executeViewWrite("a", () -> writes.add("update"));
        pool.executeViewWrite("b", () -> writes.add("other"));
        assertEquals(2, workers.size());
        workers.removeLast().run();
        workers.removeFirst().run();
        assertEquals(Arrays.asList("other", "active", "update", "closed"), writes);
        assertTrue(workers.isEmpty());
    }

    @Test public void shutdownDiscardsPendingWritesAndOldWorkersCannotDrainNewQueues() {
        pool.executeViewWrite("a", () -> writes.add("old"));
        pool.executeViewWrite("a", () -> writes.add("old close"));
        pool.shutDown();
        pool.executor = manualExecutor();
        pool.executeViewWrite("a", () -> writes.add("new"));
        workers.removeFirst().run();
        assertTrue(writes.isEmpty());
        workers.removeFirst().run();
        assertEquals(Collections.singletonList("new"), writes);
    }

    @Test public void failedWritesAndRejectedWorkersCannotStrandTheNextSummary() {
        reject = true;
        assertThrows(RejectedExecutionException.class,
                () -> pool.executeViewWrite("a", () -> writes.add("rejected")));
        reject = false;
        pool.executeViewWrite("a", () -> { throw new IllegalStateException("write failed"); });
        pool.executeViewWrite("a", () -> writes.add("closed"));
        workers.removeFirst().run();
        assertEquals(Collections.singletonList("closed"), writes);
    }
}
