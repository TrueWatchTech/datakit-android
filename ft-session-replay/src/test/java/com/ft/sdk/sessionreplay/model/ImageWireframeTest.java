package com.ft.sdk.sessionreplay.model;

import org.junit.Test;

import static org.junit.Assert.*;

public class ImageWireframeTest {
    @Test public void publishedCopiesKeepTheirOwnClipAndResourceState() {
        ImageWireframe source = new ImageWireframe(1L, 2L, 3L, 40L, 50L, null,
                null, null, null, null, null, true);
        source.setPermanentId("image");
        WireframeClip viewport = new WireframeClip(1L, 2L, 3L, 4L);
        source.applyViewportClip(viewport);
        source.setResourceId("ready");
        source.setEmpty(false);
        WireframeClip parent = new WireframeClip(5L, 6L, 7L, 8L);
        ImageWireframe clipped = (ImageWireframe) source.setClip(parent);
        assertNotSame(source, clipped);
        assertSame(viewport, source.getClip());
        assertSame(parent, clipped.getClip());
        assertEquals("image", clipped.getPermanentId());
        source.setResourceId("changed");
        assertEquals("ready", clipped.getResourceId());
        assertFalse(clipped.getEmpty());
        assertEquals(clipped, ImageWireframe.fromJson(clipped.toJson().toString()));
    }
}
