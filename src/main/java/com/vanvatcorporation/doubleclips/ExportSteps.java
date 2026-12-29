package com.vanvatcorporation.doubleclips;

import java.util.ArrayList;
import java.util.List;

/**
 * The tasks of one export and how far they are, for the progress screen: every task is a piece of the border around the picture, as
 * long as its share of the work. The same file is in the Desktop and the Android app (iOS: ExportSteps in ExportCards.swift). Plain Java.
 */
public final class ExportSteps {

    public enum Step {
        PREPARE("Preparing clips", 0.12), RENDER("Rendering the video", 1), SMOOTH("Optical flow", 0.8),
        SOUND("Mixing the sound", 0.12), FINISH("Finishing the file", 0.12);

        /** English, the key of its translation. */
        public final String title;
        final double weight;

        Step(String title, double weight) {
            this.title = title;
            this.weight = weight;
        }
    }

    private final List<Step> steps = new ArrayList<>();
    private int current = 0;
    private double fraction = 0;
    private boolean finished;
    private final long startedAt = System.currentTimeMillis();

    public ExportSteps(Step... steps) {
        for (Step step : steps) if (step != null) this.steps.add(step);
        if (this.steps.isEmpty()) this.steps.add(Step.FINISH);
    }

    public int count() { return steps.size(); }
    public Step step(int index) { return steps.get(index); }
    public int current() { return current; }

    /** The export is at {@code step}, {@code done} (0 ... 1) of it. Never goes back; a step this export doesn't have is ignored. */
    public void at(Step step, double done) {
        int index = steps.indexOf(step);
        if (finished || index < current) return;
        double value = Double.isNaN(done) ? 0 : Math.max(0, Math.min(1, done));
        fraction = index == current ? Math.max(fraction, value) : value;
        current = index;
    }

    public void finish() {
        finished = true;
        current = steps.size() - 1;
        fraction = 1;
    }

    public boolean isFinished() { return finished; }

    /** How much of this task is done, 0 ... 1. */
    public double done(int index) { return index < current ? 1 : index > current ? 0 : fraction; }

    /** Its share of the whole, 0 ... 1. */
    public double share(int index) {
        double all = 0;
        for (Step s : steps) all += s.weight;
        return steps.get(index).weight / all;
    }

    public double total() {
        if (finished) return 1;     // the shares add up to a hair less than 1: the screen stayed at 99%
        double total = 0;
        for (int i = 0; i < steps.size(); i++) total += share(i) * done(i);
        return Math.min(1, total);
    }

    /** Seconds left at the speed so far; -1 while that says nothing yet. */
    public long secondsLeft() {
        double total = total();
        long elapsed = System.currentTimeMillis() - startedAt;
        if (finished || total < 0.03 || elapsed < 3000) return -1;
        return Math.max(1, Math.round(elapsed / 1000.0 * (1 - total) / total));
    }
}
