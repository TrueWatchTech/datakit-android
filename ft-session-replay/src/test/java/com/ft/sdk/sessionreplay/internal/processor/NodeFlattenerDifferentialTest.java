package com.ft.sdk.sessionreplay.internal.processor;

import com.ft.sdk.sessionreplay.internal.recorder.Node;
import com.ft.sdk.sessionreplay.model.ImageWireframe;
import com.ft.sdk.sessionreplay.model.PlaceholderWireframe;
import com.ft.sdk.sessionreplay.model.ShapeBorder;
import com.ft.sdk.sessionreplay.model.ShapeStyle;
import com.ft.sdk.sessionreplay.model.ShapeWireframe;
import com.ft.sdk.sessionreplay.model.TextStyle;
import com.ft.sdk.sessionreplay.model.TextWireframe;
import com.ft.sdk.sessionreplay.model.WebviewWireframe;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.model.WireframeClip;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;

public class NodeFlattenerDifferentialTest {
    private static final ShapeStyle OPAQUE = new ShapeStyle("#112233Ff", 1f, null);
    private static final ShapeStyle HEATMAP = new ShapeStyle("#00000000", 0f, null);
    private final BoundsUtils bounds = new BoundsUtils();

    @Test
    public void matchesForwardScanAcrossMixedSnapshots() {
        NodeFlattener flattener = new NodeFlattener();
        for (int seed = 0; seed < 150; seed++) {
            // Text and placeholder setClip mutate their inputs. Use fresh trees for each algorithm.
            List<Wireframe> expected = referenceFlatten(tree(new Random(seed), 0, Collections.emptyList()));
            List<Wireframe> actual = flattener.flattenNode(tree(new Random(seed), 0, Collections.emptyList()));
            Assert.assertEquals("seed " + seed, expected, actual);
        }
    }

    @Test
    public void invalidOpaqueFramesStillCoverClippedLowerFrames() {
        WireframeClip collapsed = new WireframeClip(0L, 0L, 10L, 0L);
        ShapeWireframe bottom = new ShapeWireframe(1, 0, 0, 10, 10, collapsed, HEATMAP, null);
        ShapeWireframe top = new ShapeWireframe(2, 10, 0, 0, 10, null, OPAQUE, null);
        Node root = new Node(Arrays.asList(bottom, top), null, null);
        Assert.assertTrue(new NodeFlattener().flattenNode(root).isEmpty());
    }

    @Test
    public void coverageIsPerRectangleAndRetainsDrawOrderAndWebviewSlots() {
        Wireframe heatmap = new ShapeWireframe(1, 0, 0, 20, 10, null, HEATMAP, null)
                .setPermanentId("binding");
        Wireframe left = new PlaceholderWireframe(2, 0, 0, 10, 10, null, "hidden");
        Wireframe right = new WebviewWireframe(3L, 10L, 0L, 10L, 10L, null, null, null, "slot", false);
        Wireframe buried = new ShapeWireframe(4, 11, 1, 2, 2, null, OPAQUE, null);
        Node root = new Node(Arrays.asList(heatmap, left, buried, right), null, null);
        Assert.assertEquals(Arrays.asList(heatmap, left, right), new NodeFlattener().flattenNode(root));
    }

    @Test
    public void sharedParentListIsOnlyCachedDuringOnePass() {
        NodeFlattener flattener = new NodeFlattener();
        List<Wireframe> parents = new LinkedList<>();
        parents.add(new ShapeWireframe(1, 2, 0, 10, 10, null, OPAQUE, null));
        ShapeWireframe child = new ShapeWireframe(2, 0, 0, 10, 10, null, HEATMAP, null);
        Node root = new Node(Collections.singletonList(child), null, parents);
        Assert.assertEquals(2L, ((ShapeWireframe) flattener.flattenNode(root).get(0)).getClip().getLeft());
        parents.set(0, new ShapeWireframe(1, 4, 0, 10, 10, null, OPAQUE, null));
        Assert.assertEquals(4L, ((ShapeWireframe) flattener.flattenNode(root).get(0)).getClip().getLeft());
    }

    @Test
    public void respectsCustomWireframeDecisions() {
        WireframeUtils custom = new WireframeUtils() {
            @Override
            public boolean checkWireframeIsCovered(Wireframe wireframe, List<Wireframe> above) {
                return !above.isEmpty();
            }
        };
        Wireframe first = new ShapeWireframe(1, 0, 0, 10, 10, null, OPAQUE, null);
        Wireframe last = new ShapeWireframe(2, 20, 0, 10, 10, null, HEATMAP, null);
        Node root = new Node(Arrays.asList(first, last), null, null);
        Assert.assertEquals(Collections.singletonList(last), new NodeFlattener(custom).flattenNode(root));
    }

    @Test
    public void opacitySupportsAllNumericTypesAndMixedCaseAlpha() {
        Assert.assertTrue(new ShapeStyle("#aabbccFF", 1, null).isFullyOpaque());
        Assert.assertFalse(new ShapeStyle("#aabbccFF", 0.5d, null).isFullyOpaque());
        Assert.assertFalse(new ShapeStyle("#aabbccFF", 0.99999999d, null).isFullyOpaque());
        Assert.assertTrue(new ShapeStyle("#aabbccff", null, null).isFullyOpaque());
        Assert.assertTrue(OPAQUE.hasNonTranslucentColor());
        Assert.assertFalse(HEATMAP.hasNonTranslucentColor());
        Assert.assertFalse(new ShapeStyle(null, 1, null).hasNonTranslucentColor());
        Assert.assertFalse(new ShapeStyle("#", 1, null).hasNonTranslucentColor());
    }

    private Node tree(Random random, int depth, List<Wireframe> parents) {
        List<Wireframe> frames = new ArrayList<>();
        int size = random.nextInt(5);
        for (int i = 0; i < size; i++) {
            frames.add(frame(random).setPermanentId("binding-" + i));
        }
        List<Node> children = new LinkedList<>();
        if (depth < 3) {
            List<Wireframe> shared = new LinkedList<>(parents);
            shared.addAll(frames);
            for (int i = 0; i < 3; i++) {
                children.add(tree(random, depth + 1, shared));
            }
        }
        return new Node(frames, children, parents);
    }

    private Wireframe frame(Random r) {
        long id = r.nextInt(12);
        long x = r.nextInt(45) - 10, y = r.nextInt(45) - 10;
        long w = r.nextInt(60) - 2, h = r.nextInt(60) - 2;
        WireframeClip clip = r.nextBoolean() ? null :
                new WireframeClip((long) r.nextInt(8), null, 2L, (long) r.nextInt(6));
        switch (r.nextInt(6)) {
            case 0:
                return new TextWireframe(id, x, y, w, h, clip, r.nextBoolean() ? OPAQUE : null,
                        null, "text", new TextStyle("sans-serif", 12, "#ffffffff"), null);
            case 1:
                return new ImageWireframe(id, x, y, w, h, clip, OPAQUE, null,
                        null, "resource", "image/webp", false);
            case 2:
                return new PlaceholderWireframe(id, x, y, w, h, clip, "image");
            case 3:
                return new WebviewWireframe(id, x, y, w, h, clip, null, null, "slot-" + id, r.nextBoolean());
            case 4:
                return new ShapeWireframe(id, x, y, w, h, clip, null,
                        r.nextBoolean() ? new ShapeBorder("#ffffffff", 1) : null);
            default:
                return new ShapeWireframe(id, x, y, w, h, clip, r.nextBoolean() ? HEATMAP : OPAQUE, null);
        }
    }

    // The previous algorithm clips against each parent and checks all later frames, including invalid ones.
    private List<Wireframe> referenceFlatten(Node root) {
        List<Wireframe> all = new ArrayList<>();
        collect(root, all);
        WireframeUtils utils = new WireframeUtils();
        List<Wireframe> visible = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            Wireframe frame = all.get(i);
            if (utils.checkWireframeIsValid(frame) &&
                    !utils.checkWireframeIsCovered(frame, all.subList(i + 1, all.size()))) {
                visible.add(frame);
            }
        }
        return visible;
    }

    private void collect(Node node, List<Wireframe> result) {
        for (Wireframe frame : node.getWireframes()) {
            WireframeBounds b = bounds.resolveBounds(frame);
            WireframeClip previous = originalClip(frame);
            long top = previous == null ? 0 : previous.getTop();
            long left = previous == null ? 0 : previous.getLeft();
            long bottom = previous == null ? 0 : previous.getBottom();
            long right = previous == null ? 0 : previous.getRight();
            for (Wireframe parent : node.getParents()) {
                WireframeBounds p = bounds.resolveBounds(parent);
                top = Math.max(top, p.getTop() - b.getTop());
                left = Math.max(left, p.getLeft() - b.getLeft());
                bottom = Math.max(bottom, b.getBottom() - p.getBottom());
                right = Math.max(right, b.getRight() - p.getRight());
            }
            result.add(frame.setClip(top > 0 || left > 0 || bottom > 0 || right > 0
                    ? new WireframeClip(top, bottom, left, right) : null));
        }
        for (Node child : node.getChildren()) {
            collect(child, result);
        }
    }

    private WireframeClip originalClip(Wireframe frame) {
        if (frame instanceof ShapeWireframe) return ((ShapeWireframe) frame).getClip();
        if (frame instanceof ImageWireframe) return ((ImageWireframe) frame).getClip();
        if (frame instanceof PlaceholderWireframe) return ((PlaceholderWireframe) frame).getClip();
        if (frame instanceof TextWireframe) return ((TextWireframe) frame).getClip();
        return ((WebviewWireframe) frame).getClip();
    }
}
