package dev.openf3.app.service;

import android.util.Log;
import dev.openf3.app.proto.ScooterState;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Lightweight in-process bus for state snapshots and rolling diagnostic logs.
 */
public final class ScooterStateBus {
    public interface Listener {
        void onStateChanged(ScooterState state);
        void onLogAdded(String line);
    }

    private static final int MAX_LOGS = 200;
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static final Deque<String> logs = new ArrayDeque<>();
    private static final SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private static volatile ScooterState current = new ScooterState.Builder().build();
    private static volatile boolean uiVisible = false;
    private static volatile boolean tachoActive = false;

    private ScooterStateBus() {}

    public static void addListener(Listener l) {
        listeners.addIfAbsent(l);
        l.onStateChanged(current);
    }

    public static void removeListener(Listener l) {
        listeners.remove(l);
    }

    public static ScooterState getState() {
        return current;
    }

    public static void publish(ScooterState state) {
        current = state;
        for (Listener l : listeners) {
            l.onStateChanged(state);
        }
    }

    public static void log(String msg) {
        Log.i("OpenF3", msg);
        String line;
        synchronized (logs) {
            line = fmt.format(new Date()) + "  " + msg;
            logs.addLast(line);
            while (logs.size() > MAX_LOGS) {
                logs.removeFirst();
            }
        }
        for (Listener l : listeners) {
            l.onLogAdded(line);
        }
    }

    public static List<String> getLogs() {
        synchronized (logs) {
            return new ArrayList<>(logs);
        }
    }

    public static void setUiVisible(boolean visible) {
        uiVisible = visible;
    }

    public static boolean isUiVisible() {
        return uiVisible;
    }

    public static void setTachoActive(boolean active) {
        tachoActive = active;
    }

    public static boolean isTachoActive() {
        return tachoActive;
    }
}
