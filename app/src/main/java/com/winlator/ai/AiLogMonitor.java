package com.winlator.ai;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight in-memory tap for guest stderr lines. It only records lines emitted after start(),
 * so older historical logs cannot be mistaken for the user's reproduction.
 */
public final class AiLogMonitor {
    private static final Object LOCK = new Object();
    private static final int MAX_LINES = 2000;
    private static final ArrayList<Line> LINES = new ArrayList<>();
    private static int activeContainerId = -1;
    private static long startedAt;
    private static Session lastStopped;
    private static boolean reproFinished;
    private static int reproFinishedContainerId = -1;

    private AiLogMonitor() {}

    public static final class Line {
        public final long atMillis;
        public final String text;

        Line(long atMillis, String text) {
            this.atMillis = atMillis;
            this.text = text;
        }
    }

    public static final class Session {
        public final int containerId;
        public final long startedAt;
        public final long endedAt;
        public final List<Line> lines;
        public final boolean hasNewLogs;

        Session(int containerId, long startedAt, long endedAt, List<Line> lines, boolean hasNewLogs) {
            this.containerId = containerId;
            this.startedAt = startedAt;
            this.endedAt = endedAt;
            this.lines = lines;
            this.hasNewLogs = hasNewLogs;
        }

        public String rawSummary() {
            StringBuilder out = new StringBuilder();
            SimpleDateFormat format = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ENGLISH);
            for (Line line : lines) {
                if (out.length() > 0) out.append('\n');
                out.append('[').append(format.format(new Date(line.atMillis))).append("] ").append(line.text);
            }
            return out.toString();
        }
    }

    public static void start(int containerId) {
        synchronized (LOCK) {
            activeContainerId = containerId;
            startedAt = System.currentTimeMillis();
            LINES.clear();
            lastStopped = null;
            reproFinished = false;
            reproFinishedContainerId = -1;
        }
    }

    public static boolean isActive(int containerId) {
        synchronized (LOCK) {
            return activeContainerId == containerId;
        }
    }

    public static boolean isActiveAny() {
        synchronized (LOCK) {
            return activeContainerId >= 0;
        }
    }

    /** Called from DeviceProfileFileLogger.containerLine on the guest-reader thread. */
    public static void onContainerLine(String text) {
        if (text == null) return;
        synchronized (LOCK) {
            if (activeContainerId < 0) return;
            LINES.add(new Line(System.currentTimeMillis(), text));
            while (LINES.size() > MAX_LINES) LINES.remove(0);
        }
    }

    public static Session stop(int containerId) {
        synchronized (LOCK) {
            if (activeContainerId != containerId) return lastStopped != null && lastStopped.containerId == containerId
                ? lastStopped : null;
            long ended = System.currentTimeMillis();
            ArrayList<Line> copy = new ArrayList<>(LINES);
            boolean fresh = false;
            for (Line line : copy) {
                if (line.atMillis > startedAt) {
                    fresh = true;
                    break;
                }
            }
            Session session = new Session(containerId, startedAt, ended, copy, fresh);
            lastStopped = session;
            activeContainerId = -1;
            LINES.clear();
            return session;
        }
    }

    public static Session consumeStopped(int containerId) {
        synchronized (LOCK) {
            if (lastStopped == null || lastStopped.containerId != containerId) return null;
            Session session = lastStopped;
            lastStopped = null;
            return session;
        }
    }

    /** Called by the container page when the user taps "Reproduce done". */
    public static void markReproFinished(int containerId) {
        synchronized (LOCK) {
            reproFinished = true;
            reproFinishedContainerId = containerId;
        }
    }

    public static boolean consumeReproFinished(int containerId) {
        synchronized (LOCK) {
            boolean finished = reproFinished && reproFinishedContainerId == containerId;
            reproFinished = false;
            reproFinishedContainerId = -1;
            return finished;
        }
    }

    public static Session stopAndConsume(int containerId) {
        Session session = stop(containerId);
        return consumeStopped(containerId);
    }
}
