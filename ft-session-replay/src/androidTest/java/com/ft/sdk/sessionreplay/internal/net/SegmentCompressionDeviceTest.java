package com.ft.sdk.sessionreplay.internal.net;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.zip.Adler32;
import java.util.zip.InflaterInputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

@RunWith(AndroidJUnit4.class)
public class SegmentCompressionDeviceTest {
    @Test public void androidDeflaterProducesJoinableUtf8Segments() throws Exception {
        BytesCompressor compressor = new BytesCompressor();
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        Adler32 checksum = new Adler32();
        for (int i = 0; i < 2; i++) {
            StringBuilder text = new StringBuilder();
            for (int j = 0; j < 3000; j++) text.append("界面🙂").append(j).append('-').append(i).append('\n');
            byte[] raw = text.toString().getBytes(StandardCharsets.UTF_8);
            BytesCompressor.CompressedData result = compressor.compress(output -> {
                OutputStreamWriter writer = new OutputStreamWriter(output, StandardCharsets.UTF_8);
                writer.write(text.toString());
                writer.flush();
            });
            assertEquals(raw.length, result.rawSize);
            checksum.update(raw);
            expected.write(raw);
            int offset = i == 0 ? 0 : BytesCompressor.HEADER_SIZE_IN_BYTES;
            joined.write(result.bytes, offset, result.bytes.length - offset - BytesCompressor.CHECKSUM_FLAG_SIZE_IN_BYTES);
        }
        joined.write(new byte[]{3, 0});
        for (int shift = 24; shift >= 0; shift -= 8) joined.write((int) (checksum.getValue() >>> shift) & 255);
        ByteArrayOutputStream decoded = new ByteArrayOutputStream();
        try (InflaterInputStream input = new InflaterInputStream(new ByteArrayInputStream(joined.toByteArray()))) {
            byte[] buffer = new byte[4096];
            for (int n; (n = input.read(buffer)) >= 0;) decoded.write(buffer, 0, n);
        }
        assertArrayEquals(expected.toByteArray(), decoded.toByteArray());
    }
}
