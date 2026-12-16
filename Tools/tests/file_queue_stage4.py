#!/usr/bin/env python3
"""Stage 4 regression checks for the Java-owned priority queue invariants."""
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
QUEUE = ROOT / 'TMessagesProj/src/main/java/org/telegram/messenger/FileLoaderPriorityQueue.java'

fixture = r'''
package org.telegram.messenger;

import java.util.ArrayList;
import java.util.List;

class DispatchQueue2 {
    final List<Runnable> pending = new ArrayList<>();
    void cancelRunnable(Runnable runnable) { pending.remove(runnable); }
    void postRunnable(Runnable runnable, long delay) { pending.add(runnable); }
    void clear() { pending.clear(); }
    void drain() { while (!pending.isEmpty()) pending.remove(0).run(); }
}

class MessagesController {
    static final MessagesController INSTANCE = new MessagesController();
    static class IntValue {
        int value;
        IntValue(int value) { this.value = value; }
        int get() { return value; }
        void set(int value) { this.value = value; }
    }
    static class Config {
        final IntValue largeQueueMaxActiveOperations = new IntValue(2);
        final IntValue smallQueueMaxActiveOperations = new IntValue(2);
    }
    final Config config = new Config();
    static MessagesController getInstance(int account) { return INSTANCE; }
}

class DownloadSpeedEstimator {
    static boolean fast;
    static boolean isFast() { return fast; }
}

class FileLoadOperation {
    final int priority;
    boolean isStory;
    boolean preFinished;
    boolean storyStartData;
    Object parentObject;
    int starts;
    int pauses;
    int cancels;

    FileLoadOperation(int priority) { this.priority = priority; }
    int getPriority() { return priority; }
    boolean wasStarted() { return starts != 0; }
    boolean hasStoryStartData() { return storyStartData; }
    void start() { starts++; }
    void pause() { pauses++; }
    void cancel() { cancels++; }
}

public final class FileQueueStage4Harness {
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void priorityTiesRemainStable() {
        FileLoaderPriorityQueue queue = new FileLoaderPriorityQueue(0, "ties", FileLoaderPriorityQueue.TYPE_SMALL, new DispatchQueue2());
        FileLoadOperation first = new FileLoadOperation(100);
        FileLoadOperation tied = new FileLoadOperation(100);
        FileLoadOperation high = new FileLoadOperation(101);
        queue.add(first);
        queue.add(tied);
        queue.add(high);
        check(queue.allOperations.get(0) == high, "higher priority must sort first");
        check(queue.allOperations.get(1) == first && queue.allOperations.get(2) == tied,
                "equal priorities must preserve insertion order");
    }

    static void activeCapAndPreFinishedUseTheJavaPlan() {
        MessagesController.INSTANCE.config.smallQueueMaxActiveOperations.set(2);
        FileLoaderPriorityQueue queue = new FileLoaderPriorityQueue(0, "cap", FileLoaderPriorityQueue.TYPE_SMALL, new DispatchQueue2());
        FileLoadOperation first = new FileLoadOperation(3);
        FileLoadOperation preFinished = new FileLoadOperation(2);
        preFinished.preFinished = true;
        FileLoadOperation waiting = new FileLoadOperation(1);
        queue.add(first);
        queue.add(preFinished);
        queue.add(waiting);
        queue.checkLoadingOperations(true);
        check(first.starts == 1 && waiting.starts == 1, "preFinished must not consume the active slot");
        check(preFinished.starts == 0, "preFinished must remain outside start calls");
    }

    static void visibleStoryPausesOtherLargeWork() {
        MessagesController.INSTANCE.config.largeQueueMaxActiveOperations.set(2);
        DownloadSpeedEstimator.fast = false;
        DispatchQueue2 worker = new DispatchQueue2();
        FileLoaderPriorityQueue queue = new FileLoaderPriorityQueue(0, "stories", FileLoaderPriorityQueue.TYPE_LARGE, worker);
        FileLoadOperation story = new FileLoadOperation(FileLoaderPriorityQueue.PRIORITY_VALUE_MAX);
        story.isStory = true;
        story.storyStartData = false;
        FileLoadOperation other = new FileLoadOperation(FileLoaderPriorityQueue.PRIORITY_VALUE_NORMAL);
        other.starts = 1; // An already active operation must be paused, not duplicated.
        queue.add(story);
        queue.add(other);
        queue.checkLoadingOperations(true);
        check(story.starts == 1, "visible story must be admitted");
        check(other.pauses == 1, "visible story must pause other large work");
        worker.clear();
    }

    static void cancelReleasesTheNextOperation() {
        MessagesController.INSTANCE.config.smallQueueMaxActiveOperations.set(1);
        DispatchQueue2 worker = new DispatchQueue2();
        FileLoaderPriorityQueue queue = new FileLoaderPriorityQueue(0, "cancel", FileLoaderPriorityQueue.TYPE_SMALL, worker);
        FileLoadOperation active = new FileLoadOperation(2);
        FileLoadOperation waiting = new FileLoadOperation(1);
        queue.add(active);
        queue.add(waiting);
        queue.checkLoadingOperations(true);
        queue.cancel(active);
        worker.drain();
        check(active.cancels == 1, "cancel must reach the operation once");
        check(waiting.starts == 1, "cancel must schedule and release waiting work");
    }

    public static void main(String[] args) {
        priorityTiesRemainStable();
        activeCapAndPreFinishedUseTheJavaPlan();
        visibleStoryPausesOtherLargeWork();
        cancelReleasesTheNextOperation();
        System.out.println("FileLoaderPriorityQueue Stage 4 invariants: OK");
    }
}
'''

with tempfile.TemporaryDirectory() as temp:
    temp_path = Path(temp)
    fixture_path = temp_path / 'FileQueueStage4Harness.java'
    fixture_path.write_text(fixture, encoding='utf-8')
    subprocess.run([
        'javac', '-encoding', 'UTF-8', '-d', temp,
        str(QUEUE), str(fixture_path),
    ], check=True)
    subprocess.run([
        'java', '-cp', temp, 'org.telegram.messenger.FileQueueStage4Harness',
    ], check=True, timeout=30)
