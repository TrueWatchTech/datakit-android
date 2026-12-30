/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.internal.processor;

import com.ft.sdk.sessionreplay.internal.recorder.Node;
import com.ft.sdk.sessionreplay.model.Wireframe;
import com.ft.sdk.sessionreplay.model.WireframeClip;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.ListIterator;

public class NodeFlattener {
    private final WireframeUtils wireframeUtils;

    public NodeFlattener() {
        this(new WireframeUtils());
    }

    public NodeFlattener(WireframeUtils wireframeUtils) {
        this.wireframeUtils = wireframeUtils;
    }

    public List<Wireframe> flattenNode(Node root) {
        ArrayDeque<Node> stack = new ArrayDeque<>();
        ArrayList<Wireframe> list = new ArrayList<>();
        boolean standard = wireframeUtils.usesStandardBounds();
        // SnapshotProducer shares a parents list among siblings. Never reuse it across snapshots.
        IdentityHashMap<List<Wireframe>, WireframeBounds> parentBounds = new IdentityHashMap<>();
        stack.push(root);

        while (!stack.isEmpty()) {
            Node node = stack.pop();
            List<Wireframe> parents = node.getParents();
            for (Wireframe wireframe : node.getWireframes()) {
                WireframeClip clip = standard
                        ? wireframeUtils.resolveWireframeClip(wireframe, parents, parentBounds)
                        : wireframeUtils.resolveWireframeClip(wireframe, parents);
                list.add(wireframe.setClip(clip));
            }
            // SnapshotProducer uses a LinkedList, so reverse iteration must not use indexed access.
            List<Node> children = node.getChildren();
            if (!children.isEmpty()) {
                ListIterator<Node> iterator = children.listIterator(children.size());
                while (iterator.hasPrevious()) {
                    stack.push(iterator.previous());
                }
            }
        }

        return standard ? filterVisible(list) : filterWithCustomUtils(list);
    }

    private List<Wireframe> filterVisible(ArrayList<Wireframe> wireframes) {
        OpaqueCoverers coverers = new OpaqueCoverers();
        // Clipping is complete. Walk front to back, compacting survivors into the tail in draw order.
        int first = wireframes.size();
        for (int index = first - 1; index >= 0; index--) {
            Wireframe wireframe = wireframes.get(index);
            if (wireframeUtils.isVisible(wireframe, coverers)) {
                wireframes.set(--first, wireframe);
            }
        }
        if (first > 0) {
            wireframes.subList(0, first).clear();
        }
        return wireframes;
    }

    // Subclasses may implement different validity or coverage rules. Keep their original call order.
    private List<Wireframe> filterWithCustomUtils(List<Wireframe> wireframes) {
        List<Wireframe> filteredWireframes = new ArrayList<>();
        for (int index = 0; index < wireframes.size(); index++) {
            Wireframe wireframe = wireframes.get(index);
            if (wireframeUtils.checkWireframeIsValid(wireframe) &&
                    !wireframeUtils.checkWireframeIsCovered(wireframe, wireframes.subList(index + 1, wireframes.size()))) {
                filteredWireframes.add(wireframe);
            }
        }
        return filteredWireframes;
    }
}
