package com.charging.os;

import java.util.*;
import static com.charging.os.Simulation.*;

record Experiment(Config config, List<Step> steps, String state) {
    Experiment { steps = List.copyOf(steps); }

    Map<Policy,Stats> stats() {
        var map = new EnumMap<Policy,Stats>(Policy.class);
        for (Policy p : config.policies()) map.put(p,new Stats());
        for (Step s : steps) map.get(s.policy()).add(s);
        return map;
    }

    static Experiment compute(Config config) {
        try (var run = new ParallelRun(config)) {
            return new Experiment(config,run.request(config.input().size()).join(),"已完成");
        }
    }
}
