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
    boolean reject;
    boolean postRunnable(Runnable runnable, long delay) { return !reject && pending.add(runnable); }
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
        queue.add(first);
        check(queue.getCount() == 3, "repeated stream attachment duplicated a slot");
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

    static void pausedDownloadsDoNotStealStorySlots() {
        MessagesController.INSTANCE.config.largeQueueMaxActiveOperations.set(2);
        DownloadSpeedEstimator.fast = true;
        for (boolean related : new boolean[] {false, true}) {
            DispatchQueue2 worker = new DispatchQueue2();
            FileLoaderPriorityQueue queue = new FileLoaderPriorityQueue(0, "related", FileLoaderPriorityQueue.TYPE_LARGE, worker);
            FileLoadOperation done = new FileLoadOperation(Integer.MAX_VALUE);
            done.preFinished = true;
            FileLoadOperation story = new FileLoadOperation(FileLoaderPriorityQueue.PRIORITY_VALUE_MAX);
            story.isStory = true;
            FileLoadOperation other = new FileLoadOperation(FileLoaderPriorityQueue.PRIORITY_VALUE_MAX - 1);
            FileLoadOperation sibling = new FileLoadOperation(FileLoaderPriorityQueue.PRIORITY_VALUE_NORMAL);
            if (related) story.parentObject = sibling.parentObject = new Object();
            queue.add(done); queue.add(story); queue.add(other); queue.add(sibling);
            queue.checkLoadingOperations(true);
            check(done.starts == 0 && story.starts == 1 && other.starts == 0, "completed entry hid a visible story");
            check(sibling.starts == (related ? 1 : 0), "paused download occupied the companion slot or null parents matched");
            story.storyStartData = true;
            worker.drain();
            check(other.starts == 1, "regular download did not resume after story buffered");
        }
        DownloadSpeedEstimator.fast = false;
    }

    static void cancellationDuringStartSchedulesAnotherPass() {
        MessagesController.INSTANCE.config.smallQueueMaxActiveOperations.set(1);
        DispatchQueue2 worker = new DispatchQueue2();
        FileLoaderPriorityQueue queue = new FileLoaderPriorityQueue(0, "reentrant", FileLoaderPriorityQueue.TYPE_SMALL, worker);
        FileLoadOperation active = new FileLoadOperation(2) {
            @Override void start() { queue.cancel(this); }
        };
        FileLoadOperation waiting = new FileLoadOperation(1);
        queue.add(active); queue.add(waiting);
        worker.reject = true;
        queue.checkLoadingOperations();
        worker.reject = false;
        queue.checkLoadingOperations();
        worker.drain();
        check(active.cancels == 1 && waiting.starts == 1, "lost queue wakeup on failed post or cancellation during start");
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
        pausedDownloadsDoNotStealStorySlots();
        cancellationDuringStartSchedulesAnotherPass();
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
