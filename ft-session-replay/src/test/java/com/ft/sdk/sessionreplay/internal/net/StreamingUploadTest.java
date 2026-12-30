package com.ft.sdk.sessionreplay.internal.net;

import android.util.Pair;

import com.ft.sdk.api.SessionReplayFormData;
import com.ft.sdk.api.context.SessionReplayContext;
import com.ft.sdk.sessionreplay.SessionReplayDataUploader;
import com.ft.sdk.sessionreplay.internal.storage.RawBatchEvent;
import com.ft.sdk.sessionreplay.internal.storage.UploadResult;
import com.ft.sdk.sessionreplay.model.MobileSegment;
import com.ft.sdk.sessionreplay.utils.NoOpInternalLogger;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.zip.Adler32;
import java.util.zip.InflaterInputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 28)
public class StreamingUploadTest {
    private static byte[] inflate(byte[] bytes) throws IOException {
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(bytes))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) != -1;) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    private static byte[] batch(int index, Random random) {
        JsonObject event = new JsonObject();
        JsonArray records = new JsonArray();
        event.addProperty("application_id", "app");
        event.addProperty("session_id", "session");
        event.addProperty("view_id", "view-" + index);
        for (int j = 1000; j > 0; j--) {
            JsonObject record = new JsonObject();
            record.addProperty("type", j == 1 ? 10 : 11);
            record.addProperty("timestamp", j);
            record.addProperty("text", "界面<&>\n🙂\u2028" + random.nextLong());
            records.add(record);
        }
        event.add("records", records);
        return event.toString().getBytes(UTF_8);
    }

    @Test public void matchesLegacyNdjsonAndRemainsJoinableAcrossUploads() throws Exception {
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        Adler32 checksum = new Adler32();
        for (int groups : new int[]{1, 3}) {
            List<RawBatchEvent> events = new ArrayList<>();
            List<byte[]> raw = new ArrayList<>();
            Random random = new Random(11);
            for (int i = 0; i < groups; i++) {
                byte[] input = batch(i, random);
                raw.add(input);
                events.add(new RawBatchEvent(input, null));
            }
            NoOpInternalLogger log = new NoOpInternalLogger();
            BatchesToSegmentsMapper mapper = new BatchesToSegmentsMapper(log);
            List<Pair<MobileSegment, JsonObject>> segments = mapper.map(raw);
            assertEquals(groups, segments.size());
            StringBuilder legacy = new StringBuilder();
            for (Pair<MobileSegment, JsonObject> segment : segments) {
                legacy.append(segment.second.toString()).append('\n');
            }
            byte[] original = legacy.toString().getBytes(UTF_8);
            List<SessionReplayFormData> sent = new ArrayList<>();
            UploadResult retry = new UploadResult(503, "retry", "id");
            SessionReplayDataUploader uploader = new SessionReplayDataUploader(mapper, log, form -> {
                sent.add(form);
                return sent.size() == 1 ? null : retry;
            });
            SessionReplayContext context = new SessionReplayContext("test", "1", "app", "1");
            assertNull(uploader.upload(context, events, null));
            assertSame(retry, uploader.upload(context, events, null));
            SessionReplayFormData form = sent.get(0);
            byte[] compressed = form.getFileFields().get("segment").second;
            assertArrayEquals(original, inflate(compressed));
            assertArrayEquals(original, inflate(sent.get(1).getFileFields().get("segment").second));
            assertEquals(String.valueOf(original.length), form.getFields().get("raw_segment_size"));
            assertEquals(String.valueOf(groups * 1000), form.getFields().get("records_count"));
            assertEquals(form.getFields().get("view_id"), form.getFileFields().get("segment").first);
            checksum.update(original);
            expected.write(original);
            int offset = groups == 1 ? 0 : BytesCompressor.HEADER_SIZE_IN_BYTES;
            joined.write(compressed, offset, compressed.length - offset - BytesCompressor.CHECKSUM_FLAG_SIZE_IN_BYTES);
        }
        joined.write(new byte[]{3, 0});
        for (int shift = 24; shift >= 0; shift -= 8) joined.write((int) (checksum.getValue() >>> shift) & 255);
        assertArrayEquals(expected.toByteArray(), inflate(joined.toByteArray()));
    }
}
