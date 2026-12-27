package com.charging.os;

import java.util.*;
import java.util.concurrent.*;
import static com.charging.os.Simulation.*;

/** 每轮由界面请求一个地址或一批地址。工作线程在轮次之间阻塞，不轮询。 */
final class ParallelRun implements AutoCloseable {
    private final List<ExecutorService> workers = new ArrayList<>();
    private final List<Simulation> engines = new ArrayList<>();
    private final Phaser barrier;
    private final int width;

    ParallelRun(Config c) {
        width = c.policies().size();
        barrier = new Phaser(width);
        for (Policy p : c.policies()) {
            engines.add(new Simulation(c,p));
            workers.add(Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("pager-"+p).factory()));
        }
    }

    CompletableFuture<List<Step>> request(int count) {
        Step[] result = new Step[count*width];
        var tasks = new CompletableFuture<?>[width];
        for (int i=0;i<width;i++) {
            int lane=i;
            tasks[i] = CompletableFuture.runAsync(() -> {
                try {
                    if (barrier.arriveAndAwaitAdvance()<0) throw new CancellationException();
                    for (int j=0;j<count;j++) {
                        result[j*width+lane]=engines.get(lane).advance();
                        if (barrier.arriveAndAwaitAdvance()<0) throw new CancellationException();
                    }
                } catch (Throwable e) {
                    barrier.forceTermination();
                    throw e;
                }
            }, workers.get(i));
        }
        return CompletableFuture.allOf(tasks).thenApply(done -> List.of(result));
    }

    public void close() {
        barrier.forceTermination();
        workers.forEach(ExecutorService::shutdownNow);
    }
}
