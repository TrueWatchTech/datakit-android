package com.ft.sdk.sessionreplay.internal.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

public class BytesCompressor {

    public byte[] compressBytes(byte[] uncompressedData) throws IOException {
        return compress(out -> out.write(uncompressedData)).bytes;
    }

    public interface PayloadWriter {
        void write(OutputStream stream) throws IOException;
    }

    public static final class CompressedData {
        public final byte[] bytes;
        public final long rawSize;

        private CompressedData(byte[] bytes, long rawSize) {
            this.bytes = bytes;
            this.rawSize = rawSize;
        }
    }

    /** Keep each zlib payload joinable by ending on a byte boundary before the final block. */
    public CompressedData compress(PayloadWriter source) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Deflater deflater = new Deflater(COMPRESSION_LEVEL);
        try (DeflaterOutputStream stream = new DeflaterOutputStream(output, deflater, 8192, true)) {
            source.write(stream);
            stream.flush(); // SYNC_FLUSH, without resetting the checksum.
            stream.finish();
            return new CompressedData(output.toByteArray(), deflater.getBytesRead());
        } finally {
            deflater.end();
        }
    }

    public static final int HEADER_SIZE_IN_BYTES = 2;
    public static final int SYNC_FLAG_SIZE_IN_BYTES = 4;
    public static final int CHECKSUM_FLAG_SIZE_IN_BYTES = 6;

    // Match the compression level used in the Browser SDK.
    private static final int COMPRESSION_LEVEL = 6;
}
