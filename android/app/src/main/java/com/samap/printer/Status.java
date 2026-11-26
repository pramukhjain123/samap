package com.samap.printer;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** What the service is doing right now, read by the screen once a second. */
final class Status {
    private Status() {}

    static volatile boolean running;
    static volatile String main = "Stopped";
    static volatile String printer = "";
    static volatile String alertTitle = "";
    static volatile String alertText = "";

    private static final ArrayDeque<String> LOG = new ArrayDeque<>();
    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss", Locale.US);

    static synchronized void log(String line) {
        LOG.addFirst(TIME.format(new Date()) + "  " + line);
        while (LOG.size() > 40) LOG.removeLast();
    }

    static synchronized String logText() {
        StringBuilder b = new StringBuilder();
        for (String s : LOG) b.append(s).append('\n');
        return b.toString();
    }
}
