package org.telegram.messenger;



import java.util.ArrayList;

public class FileLoaderPriorityQueue {

    public static final int TYPE_SMALL = 0;
    public static final int TYPE_LARGE = 1;
    String name;
    int type;
    int currentAccount;

    public ArrayList<FileLoadOperation> allOperations = new ArrayList<>();
    public ArrayList<FileLoadOperation> tmpListOperations = new ArrayList<>();

    public final static int PRIORITY_VALUE_MAX = (1 << 20);
    public final static int PRIORITY_VALUE_NORMAL = (1 << 16);
    public final static int PRIORITY_VALUE_LOW = 0;

    final DispatchQueue2 workerQueue;

    boolean checkOperationsScheduled = false;
    private final Runnable checkVisibleStoryRunnable = () -> checkLoadingOperations();

    private final Runnable checkOperationsRunnable = () -> {
        // A synchronous cancellation from start() must be able to schedule the next pass.
        checkOperationsScheduled = false;
        checkLoadingOperationInternal();
    };

    FileLoaderPriorityQueue(int currentAccount, String name, int type, DispatchQueue2 workerQueue) {
        this.currentAccount = currentAccount;
        this.name = name;
        this.type = type;
        this.workerQueue = workerQueue;
    }

    public void add(FileLoadOperation operation) {
        if (operation == null) {
            return;
        }
        int priority = operation.getPriority();
        int old = allOperations.indexOf(operation);
        if (old >= 0) {
            // Reattaching the same stream must not move it behind its peers.
            if ((old == 0 || allOperations.get(old - 1).getPriority() >= priority) &&
                    (old + 1 == allOperations.size() || priority >= allOperations.get(old + 1).getPriority())) {
                return;
            }
            allOperations.remove(old);
        }
        int low = 0, high = allOperations.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (allOperations.get(middle).getPriority() >= priority) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        allOperations.add(low, operation);
    }

    public void cancel(FileLoadOperation operation) {
        if (operation == null) {
            return;
        }
        if (allOperations.remove(operation)) {
            operation.cancel();
            // The later failure callback cannot remove this operation a second time.
            checkLoadingOperations();
        }
    }

    public void checkLoadingOperations() {
        checkLoadingOperations(false);
    }

    public void checkLoadingOperations(boolean immediate) {
        if (immediate) {
            workerQueue.cancelRunnable(checkOperationsRunnable);
            checkOperationsRunnable.run();
            return;
        }
        if (checkOperationsScheduled) {
            return;
        }
        checkOperationsScheduled = true;
        if (!workerQueue.postRunnable(checkOperationsRunnable, 20)) {
            checkOperationsScheduled = false;
        }
    }

    private void checkLoadingOperationInternal() {
        int max = type == TYPE_LARGE ? MessagesController.getInstance(currentAccount).config.largeQueueMaxActiveOperations.get() : MessagesController.getInstance(currentAccount).config.smallQueueMaxActiveOperations.get();
        tmpListOperations.clear();
        workerQueue.cancelRunnable(checkVisibleStoryRunnable);
        // While the first visible story buffers, only its own media may share bandwidth.
        FileLoadOperation visibleStory = null;
        boolean allowRelated = false;
        boolean hasPriorityWork = false;
        for (int i = 0; i < allOperations.size(); i++) {
            FileLoadOperation operation = allOperations.get(i);
            if (operation.preFinished) {
                continue;
            }
            int priority = operation.getPriority();
            if (type == TYPE_LARGE && tmpListOperations.isEmpty() && visibleStory == null &&
                    operation.isStory && priority >= PRIORITY_VALUE_MAX && !operation.hasStoryStartData()) {
                visibleStory = operation;
                allowRelated = operation.parentObject != null && DownloadSpeedEstimator.isFast();
                workerQueue.postRunnable(checkVisibleStoryRunnable, 250);
            }
            boolean blocked = visibleStory != null && operation != visibleStory &&
                    !(allowRelated && operation.parentObject == visibleStory.parentObject);
            boolean waitForPriority = type == TYPE_LARGE && hasPriorityWork && priority <= PRIORITY_VALUE_LOW;
            // Paused unrelated downloads and completed files do not reserve slots.
            if (!blocked && !waitForPriority && tmpListOperations.size() < max) {
                tmpListOperations.add(operation);
                hasPriorityWork |= priority > PRIORITY_VALUE_LOW;
            } else if (operation.wasStarted()) {
                operation.pause();
            }
        }
        for (int i = 0; i < tmpListOperations.size(); i++) {
            tmpListOperations.get(i).start();
        }
        tmpListOperations.clear();
    }

    public boolean remove(FileLoadOperation operation) {
        if (operation == null) {
            return false;
        }
        return allOperations.remove(operation);
    }

    public int getCount() {
        return allOperations.size();
    }

    public int getPosition(FileLoadOperation fileLoadOperation) {
        return allOperations.indexOf(fileLoadOperation);
    }
}
