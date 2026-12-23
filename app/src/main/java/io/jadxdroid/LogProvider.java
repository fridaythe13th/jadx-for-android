package io.jadxdroid;

import android.util.Log;

import org.slf4j.ILoggerFactory;
import org.slf4j.IMarkerFactory;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.BasicMarkerFactory;
import org.slf4j.helpers.LegacyAbstractLogger;
import org.slf4j.helpers.MessageFormatter;
import org.slf4j.helpers.NOPMDCAdapter;
import org.slf4j.spi.MDCAdapter;
import org.slf4j.spi.SLF4JServiceProvider;

import java.util.ArrayDeque;

/** Sends jadx logs to logcat and keeps the last lines for the in-app log viewer. */
public class LogProvider implements SLF4JServiceProvider {
    private static final int MAX = 1500;
    private static final ArrayDeque<String> LINES = new ArrayDeque<>();

    private final IMarkerFactory markers = new BasicMarkerFactory();
    private final MDCAdapter mdc = new NOPMDCAdapter();

    public static void add(String line) {
        synchronized (LINES) {
            LINES.add(line);
            if (LINES.size() > MAX) {
                LINES.poll();
            }
        }
    }

    public static String dump() {
        synchronized (LINES) {
            return LINES.isEmpty() ? "(empty)" : String.join("\n", LINES);
        }
    }

    @Override
    public ILoggerFactory getLoggerFactory() {
        return L::new;
    }

    @Override
    public IMarkerFactory getMarkerFactory() {
        return markers;
    }

    @Override
    public MDCAdapter getMDCAdapter() {
        return mdc;
    }

    @Override
    public String getRequestedApiVersion() {
        return "2.0.99";
    }

    @Override
    public void initialize() {
    }

    private static class L extends LegacyAbstractLogger {
        L(String n) {
            name = n.substring(n.lastIndexOf('.') + 1);
        }

        @Override
        protected String getFullyQualifiedCallerName() {
            return null;
        }

        @Override
        protected void handleNormalizedLoggingCall(Level level, Marker marker, String msg, Object[] args, Throwable t) {
            String text = MessageFormatter.basicArrayFormat(msg, args);
            String trace = t == null ? "" : "\n" + Log.getStackTraceString(t);
            LoadLog.INSTANCE.add(String.format("%-5s ", level) + name + ": " + text + trace);
            if (level == Level.DEBUG) {
                return; // only shown in the log of the opened file
            }
            Log.println(level == Level.ERROR ? Log.ERROR : level == Level.WARN ? Log.WARN : Log.INFO, "jadx", name + ": " + text + trace);
            add(level + " " + name + ": " + text + (trace.length() > 3000 ? trace.substring(0, 3000) : trace));
        }

        @Override
        public boolean isTraceEnabled() {
            return false;
        }

        @Override
        public boolean isDebugEnabled() {
            return LoadLog.INSTANCE.getActive();
        }

        @Override
        public boolean isInfoEnabled() {
            return true;
        }

        @Override
        public boolean isWarnEnabled() {
            return true;
        }

        @Override
        public boolean isErrorEnabled() {
            return true;
        }
    }
}
