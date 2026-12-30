package com.ft.sdk.sessionreplay.internal.recorder.resources;

import android.graphics.Bitmap;
import android.util.Size;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 28)
public class BitmapCaptureTest {
    @Test
    public void preservesOrdinaryImagesAndOwnsOnlyTheCopy() {
        Bitmap source = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888);
        assertEquals(64 * 32 * 4L, BitmapCapture.estimateBytes(source));
        Bitmap copy = BitmapCapture.capture(source);
        assertNotNull(copy);
        assertNotSame(source, copy);
        assertEquals(64, copy.getWidth());
        assertEquals(32, copy.getHeight());
        assertEquals(Bitmap.Config.ARGB_8888, copy.getConfig());
        copy.recycle();
        assertFalse(source.isRecycled());
        source.recycle();
        assertEquals(Long.MAX_VALUE, BitmapCapture.estimateBytes(source));
        assertNull(BitmapCapture.capture(source));
    }

    @Test
    public void boundsAreaAndEncoderEdgeWithoutRoundingToZeroOrOverflowing() {
        assertNull(BitmapCapture.scaledSize(1080, 1920));
        assertNull(BitmapCapture.scaledSize(2560, 1024)); // exactly 10 MiB
        assertNull(BitmapCapture.scaledSize(16383, 1));
        assertEquals(new Size(16383, 1), BitmapCapture.scaledSize(16384, 1));
        assertEquals(new Size(1619, 910), BitmapCapture.scaledSize(3840, 2160));
        assertEquals(new Size(910, 1619), BitmapCapture.scaledSize(2160, 3840));
        assertEquals(new Size(1, 1619), BitmapCapture.scaledSize(1, Integer.MAX_VALUE));
        assertEquals(new Size(1619, 1619), BitmapCapture.scaledSize(Integer.MAX_VALUE, Integer.MAX_VALUE));
    }

    @Test
    public void capturesLongSoftwareImagesDirectlyInArgbAtTheReservedSize() {
        for (Bitmap.Config config : new Bitmap.Config[]{Bitmap.Config.ARGB_8888, Bitmap.Config.RGBA_F16}) {
            Bitmap source = Bitmap.createBitmap(32766, 8, config);
            source.setHasAlpha(false);
            assertEquals(16383 * 4 * 4L, BitmapCapture.estimateBytes(source));
            Bitmap copy = BitmapCapture.capture(source);
            assertNotNull(copy);
            assertEquals(16383, copy.getWidth());
            assertEquals(4, copy.getHeight());
            assertEquals(Bitmap.Config.ARGB_8888, copy.getConfig());
            assertEquals(32766, source.getWidth());
            assertFalse(source.isRecycled());
            copy.recycle();
            source.recycle();
        }
    }

    @Test
    public void reservesAlphaMaskAndConversionTogetherIncludingRowPadding() {
        Bitmap alpha = Bitmap.createBitmap(3, 5, Bitmap.Config.ALPHA_8);
        assertEquals(4 * 5 + 3 * 5 * 4L, BitmapCapture.estimateBytes(alpha));
        Bitmap copy = BitmapCapture.capture(alpha);
        assertNotNull(copy);
        assertNotSame(alpha, copy);
        assertEquals(Bitmap.Config.ALPHA_8, copy.getConfig());
        assertEquals(3, copy.getWidth());
        assertEquals(5, copy.getHeight());
        copy.recycle();
        alpha.recycle();
    }

    @Test
    public void skipsMasksAndStraightAlphaImagesTooLongToEncodeAtOriginalSize() {
        for (Bitmap.Config config : new Bitmap.Config[]{Bitmap.Config.ARGB_8888, Bitmap.Config.ALPHA_8}) {
            Bitmap source = Bitmap.createBitmap(1, 16384, config);
            source.setHasAlpha(true);
            source.setPremultiplied(false);
            assertEquals(Long.MAX_VALUE, BitmapCapture.estimateBytes(source));
            assertNull(BitmapCapture.capture(source));
            assertFalse(source.isRecycled());
            source.recycle();
        }
    }

    @Test
    public void hardwareScalingReservesTargetGpuStagingAndSoftwarePixels() {
        Bitmap source = Bitmap.createBitmap(32766, 8, Bitmap.Config.ARGB_8888);
        Bitmap hardware = source.copy(Bitmap.Config.HARDWARE, false);
        assertNotNull(hardware);
        assertEquals(3 * 16383 * 4 * 4L, BitmapCapture.estimateBytes(hardware));
        hardware.recycle();
        source.recycle();
    }
}
