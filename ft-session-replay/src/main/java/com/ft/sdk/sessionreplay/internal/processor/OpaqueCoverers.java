/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.ft.sdk.sessionreplay.internal.processor;

import java.util.ArrayList;

/** Outermost opaque rectangles already seen above the current wireframe in this snapshot. */
final class OpaqueCoverers {
    private final ArrayList<WireframeBounds> coverers = new ArrayList<>();

    boolean checkCoveredAndAdd(WireframeBounds bounds, boolean opaque, BoundsUtils utils) {
        int write = 0;
        for (int read = 0; read < coverers.size(); read++) {
            WireframeBounds other = coverers.get(read);
            if (utils.isCovering(other, bounds)) {
                // Stored rectangles never contain each other. A covered rectangle therefore
                // cannot have removed an earlier entry in this pass.
                return true;
            }
            if (opaque && !utils.isCovering(bounds, other)) {
                if (write != read) {
                    coverers.set(write, other);
                }
                write++;
            }
        }
        if (opaque) {
            while (coverers.size() > write) {
                coverers.remove(coverers.size() - 1);
            }
            coverers.add(bounds);
        }
        return false;
    }
}
