package com.ucs.server.game;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Minimal port of {@code Logic/Manager/WorkerManager.cs}: tracks builder count and which
 * buildings/obstacles currently occupy a builder.
 */
final class WorkerManager {

    private int workerCount;
    private final Set<Integer> allocated = new LinkedHashSet<>();

    void increaseWorkerCount() {
        workerCount++;
    }

    void decreaseWorkerCount() {
        if (workerCount > 0) {
            workerCount--;
        }
    }

    int workerCount() {
        return workerCount;
    }

    void allocate(int objectId) {
        allocated.add(objectId);
    }

    void deallocate(int objectId) {
        allocated.remove(objectId);
    }

    int freeWorkers() {
        return workerCount - allocated.size();
    }

    int allocatedCount() {
        return allocated.size();
    }
}
