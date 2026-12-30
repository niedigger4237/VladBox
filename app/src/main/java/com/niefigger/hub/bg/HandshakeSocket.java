package com.niefigger.hub.bg;

import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntPredicate;

/** Runs inside Go RawConn.Control, before connect (MASQUE) or listen (direct WG). */
public final class HandshakeSocket {
    private HandshakeSocket() {}

    enum Step { UNDERLAY, DUP, TYPE, BIND, PROTECT, RECHECK, CLOSE, READY }
    enum Result { OK, MISSING, CHANGED, INVALID, REJECTED, DENIED, IO, SYSTEM }

    interface Operations {
        long network();
        void duplicate() throws IOException;
        boolean isSocket() throws ErrnoException;
        void bind() throws IOException;
        boolean protect();
        void close() throws IOException;
    }

    public static long bind(int fd, long expected, Network network, ConnectivityManager cm,
                            BooleanSupplier current, IntPredicate protect, Consumer<String> trace)
            throws IOException {
        return control(fd, expected, new Operations() {
            private ParcelFileDescriptor copy;

            public long network() {
                if (network == null) return 0;
                NetworkCapabilities c = cm.getNetworkCapabilities(network);
                if (c == null || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        || c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || !current.getAsBoolean())
                    return -1;
                return network.getNetworkHandle();
            }

            public void duplicate() throws IOException {
                copy = ParcelFileDescriptor.fromFd(fd);
            }

            public boolean isSocket() throws ErrnoException {
                return OsConstants.S_ISSOCK(Os.fstat(copy.getFileDescriptor()).st_mode);
            }

            public void bind() throws IOException { network.bindSocket(copy.getFileDescriptor()); }
            public boolean protect() { return protect.test(fd); }
            public void close() throws IOException { copy.close(); }
        }, trace);
    }

    private static String event(Step step, Result result, Exception error) {
        int errno = 0;
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 5; depth++, cause = cause.getCause()) {
            if (cause instanceof ErrnoException) {
                int value = ((ErrnoException) cause).errno;
                if (value > 0 && value <= 4095) errno = value;
                break;
            }
        }
        return "HD3 socket=" + step.name() +
                " result=" + result.name() + " errno=" + errno;
    }

    private static void emit(Consumer<String> trace, String value) {
        try { trace.accept(value); } catch (RuntimeException ignored) { /* logging is optional */ }
    }

    static long control(int fd, long expected, Operations ops, Consumer<String> trace) throws IOException {
        Step step = Step.UNDERLAY;
        Result result = Result.IO;
        try {
            long generation = ops.network();
            if (generation <= 0 || (expected != 0 && generation != expected)) {
                result = generation == 0 ? Result.MISSING : Result.CHANGED;
                throw new IOException();
            }
            step = Step.DUP;
            if (fd < 0) {
                result = Result.INVALID;
                throw new IOException();
            }
            ops.duplicate();
            try {
                step = Step.TYPE;
                if (!ops.isSocket()) {
                    result = Result.INVALID;
                    throw new IOException();
                }
                step = Step.BIND;
                ops.bind();
                step = Step.PROTECT;
                if (!ops.protect()) {
                    result = Result.REJECTED;
                    throw new IOException();
                }
                step = Step.CLOSE;
            } finally {
                ops.close(); // Only the duplicate belongs to Java.
            }
            step = Step.RECHECK;
            if (ops.network() != generation) {
                result = Result.CHANGED;
                throw new IOException();
            }
            emit(trace, event(Step.READY, Result.OK, null));
            return generation;
        } catch (Exception e) {
            if (e instanceof SecurityException) result = Result.DENIED;
            else if (!(e instanceof IOException)) result = Result.SYSTEM;
            String safe = event(step, result, e);
            emit(trace, safe);
            throw new IOException(safe);
        }
    }
}
