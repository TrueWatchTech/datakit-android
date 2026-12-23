package com.ft.sdk;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class MetricPointTest {
    @Test
    public void encodesOwnedNumericSnapshotAndEscapesKeys() {
        Map<String, String> tags = new HashMap<>();
        tags.put("tag name", "a=b,c\\d");
        Map<String, Number> fields = new LinkedHashMap<>();
        fields.put("a=b", (byte) 1);
        fields.put("b", (short) 2);
        fields.put("c", 3);
        fields.put("d", 4L);
        fields.put("e", 0.125f);
        fields.put("f", 0.000000123456789);
        MetricPoint point = new MetricPoint("check out,v1", tags, fields);
        point.time = 123;
        tags.clear();
        fields.clear();
        assertEquals("check\\ out\\,v1,tag\\ name=a\\=b\\,c\\\\d a\\=b=1i,b=2i,c=3i,d=4i,e=0.125,f=1.23456789E-7 123\n",
                point.line());
    }

    @Test
    public void rejectsMalformedData() {
        for (String bad : Arrays.asList(null, "", "  ", "x\ny", "x\r", "\0x")) {
            invalid(bad, null, Collections.singletonMap("a", 1L));
            invalid("m", null, Collections.singletonMap(bad, 1L));
            invalid("m", Collections.singletonMap("k", bad), Collections.singletonMap("a", 1L));
        }
        invalid("m", null, null);
        invalid("m", null, Collections.emptyMap());
        invalid("m", Collections.singletonMap("k", "v"), Collections.singletonMap("k", 1L));
        for (Number bad : Arrays.asList(null, Double.NaN, Double.NEGATIVE_INFINITY,
                Float.POSITIVE_INFINITY, java.math.BigInteger.ONE)) {
            invalid("m", null, Collections.singletonMap("a", bad));
        }
    }

    private static void invalid(String m, Map<String, String> tags, Map<String, Number> fields) {
        try {
            new MetricPoint(m, tags, fields);
            fail("expected invalid input");
        } catch (IllegalArgumentException expected) {
            // Rejected by the encoder before asynchronous submission.
        }
    }

    @Test
    public void automaticClockSeparatesConcurrentCallsAtSameNanosecond() throws Exception {
        MetricWriter writer = new MetricWriter();
        long now = 1797700794000000000L;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Long>> results = new ArrayList<>();
            for (int i = 0; i < 30; i++) results.add(pool.submit(() -> writer.nextTime(now)));
            Set<Long> values = new HashSet<>();
            for (Future<Long> result : results) values.add(result.get());
            assertEquals(30, values.size());
            assertEquals(now, Collections.min(values).longValue());
            assertEquals(29L, Collections.max(values) - Collections.min(values));
            assertEquals(now + 60_000_000L, writer.nextTime(now + 60_000_000L));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void defaultConfigurationDoesNotRetainCallerArray() {
        String[] keys = {"app_id"};
        FTMetricsConfig config = new FTMetricsConfig().setRumLinkKeys(keys);
        keys[0] = "device_uuid";
        assertEquals(Collections.singletonList("app_id"), config.getRumLinkKeys());
        assertTrue(config.setRumLinkKeys().getRumLinkKeys().isEmpty());
    }
}
