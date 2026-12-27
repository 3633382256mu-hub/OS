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
    private final List<Policy> policies;
    private final Map<Policy,String> states=new ConcurrentHashMap<>();

    String activity(Policy p) { return states.getOrDefault(p,"等待启动"); }

    ParallelRun(Config c) {
        policies=c.policies();
        width = policies.size();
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
            Policy policy=policies.get(lane);
            states.put(policy,"已调度");
            tasks[i] = CompletableFuture.runAsync(() -> {
                try {
                    states.put(policy,"等待同步");
                    if (barrier.arriveAndAwaitAdvance()<0) throw new CancellationException();
                    for (int j=0;j<count;j++) {
                        states.put(policy,"计算中");
                        result[j*width+lane]=engines.get(lane).advance();
                        states.put(policy,"等待同步");
                        if (barrier.arriveAndAwaitAdvance()<0) throw new CancellationException();
                    }
                    states.put(policy,"本轮完成");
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
