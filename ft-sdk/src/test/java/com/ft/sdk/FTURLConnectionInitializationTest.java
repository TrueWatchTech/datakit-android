package com.ft.sdk;

import android.util.Log;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 31)
public class FTURLConnectionInitializationTest {
    private static final String WARNING = "HttpURLConnection Resource collection skipped for connections "
            + "created before RUM initialization. Check SDK initialization order.";

    private static void install(boolean debug) {
        FTSdk.install(FTSDKConfig.builder().setOnlySupportMainProcess(false)
                .setRemoteConfiguration(false).setAutoSync(false).setDebug(debug));
        assertTrue(FTSdk.isInitialized());
    }

    private static FTRUMConfig rum() {
        return new FTRUMConfig().setRumAppId("urlconnection-test")
                .setEnableTraceUserResource(true).setEnableHttpURLConnectionResource(true);
    }

    private static void assertWarnings(int expected) {
        int count = 0;
        for (ShadowLog.LogItem item : ShadowLog.getLogsForTag(FTSdk.TAG)) {
            if (item.msg.startsWith("HttpURLConnection Resource collection skipped")) {
                assertEquals(Log.WARN, item.type);
                assertEquals(WARNING, item.msg);
                count++;
            }
        }
        assertEquals(expected, count);
    }

    @After public void tearDown() {
        FTSdk.shutDown();
    }

    @Test public void connectionsBeforeInstallWarnOnlyOnceAtRumInitWithoutUrl() throws Exception {
        FTURLConnectionTest.Connection early = new FTURLConnectionTest.Connection();
        assertSame(early, FTURLConnectionInstrumentation.wrap(early));
        assertSame(early, FTURLConnectionInstrumentation.wrap(early, Proxy.NO_PROXY));
        install(true);
        assertWarnings(0);

        FTRUMConfig config = rum();
        FTSdk.initRUMWithConfig(config);
        assertWarnings(1);
        assertTrue(FTURLConnectionInstrumentation.wrap(new FTURLConnectionTest.Connection())
                instanceof FTHttpURLConnection);
        FTURLConnectionResourceReporter.activate(config);
        assertWarnings(1);
    }

    @Test public void connectionBetweenInstallAndRumInitAlsoWarns() throws Exception {
        install(true);
        FTURLConnectionTest.Connection early = new FTURLConnectionTest.Connection();
        assertSame(early, FTURLConnectionInstrumentation.wrap(early, null));
        assertWarnings(0);
        FTSdk.initRUMWithConfig(rum());
        assertWarnings(1);
    }

    @Test public void eachInstallationCanWarnForItsOwnEarlyHttpsConnections() throws Exception {
        for (int cycle = 1; cycle <= 2; cycle++) {
            URL url = new URL("https://example.invalid/private?token=secret");
            // openConnection creates a connection without performing network I/O.
            URLConnection early = url.openConnection();
            assertSame(early, FTURLConnectionInstrumentation.wrap(early));
            install(true);
            FTSdk.initRUMWithConfig(rum());
            assertWarnings(cycle);
            if (cycle == 1) FTSdk.shutDown();
        }
    }

    @Test public void debugDisabledStaysSilent() throws Exception {
        FTURLConnectionInstrumentation.wrap(new FTURLConnectionTest.Connection());
        install(false);
        FTSdk.initRUMWithConfig(rum());
        assertWarnings(0);
    }

    @Test public void disabledCollectionConsumesEarlySignalWithoutWarning() throws Exception {
        install(true);
        for (FTRUMConfig disabled : new FTRUMConfig[]{rum().setEnableTraceUserResource(false),
                rum().setEnableHttpURLConnectionResource(false), rum().setRumAppId("")}) {
            FTURLConnectionResourceReporter.shutdown();
            FTURLConnectionInstrumentation.wrap(new FTURLConnectionTest.Connection());
            FTURLConnectionResourceReporter.activate(disabled);
            FTURLConnectionResourceReporter.activate(rum());
        }
        assertWarnings(0);
    }

    @Test public void shutdownDropsPriorSignalAndNonHttpConnectionsAreIgnored() throws Exception {
        install(true);
        FTURLConnectionInstrumentation.wrap(new FTURLConnectionTest.Connection());
        FTSdk.shutDown();
        install(true);
        URLConnection file = new URLConnection(new URL("file:/test")) {
            @Override public void connect() { }
        };
        assertSame(file, FTURLConnectionInstrumentation.wrap(file));
        FTSdk.initRUMWithConfig(rum());
        assertWarnings(0);
    }
}
