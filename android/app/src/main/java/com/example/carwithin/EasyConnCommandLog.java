package com.example.carwithin;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.StringJoiner;

/** Bounded per-session command diagnostics for QJ450, without payload contents. */
final class EasyConnCommandLog {
    private static final int MAX_COMMANDS_PER_CHANNEL = 32;
    private final Set<Integer> control = new LinkedHashSet<>();
    private final Set<Integer> media = new LinkedHashSet<>();
    private boolean closed;

    synchronized void recordControl(int command) { record(control, command); }
    synchronized void recordMedia(int command) { record(media, command); }

    private void record(Set<Integer> commands, int command) {
        if (!closed && commands.size() < MAX_COMMANDS_PER_CHANNEL) commands.add(command);
    }

    synchronized String closeSummary() {
        if (closed) return null;
        closed = true;
        if (control.isEmpty() && media.isEmpty()) return null;
        return "EasyConn 命令汇总 10922=" + format(control) + " 10921=" + format(media);
    }

    private static String format(Set<Integer> commands) {
        StringJoiner result = new StringJoiner(", ", "[", "]");
        for (int command : commands) result.add("0x" + Integer.toHexString(command));
        return result.toString();
    }
}
