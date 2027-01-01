package com.rtk.crawler;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

final class Logger {
    interface Listener { void onLine(String line); }

    private static final List<String> LINES = new ArrayList<>();
    private static Listener listener;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private Logger() {}

    static void setListener(Listener l) {
        synchronized (LINES) {
            listener = l;
            if (l != null) {
                for (String line : LINES) l.onLine(line);
            }
        }
    }

    static void log(String message) {
        String line = FMT.format(new Date()) + " " + message;
        Listener l;
        synchronized (LINES) {
            LINES.add(line);
            if (LINES.size() > 300) LINES.remove(0);
            l = listener;
        }
        if (l != null) l.onLine(line);
    }
}
