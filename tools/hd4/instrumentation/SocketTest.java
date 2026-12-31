package org.nf.hd42;

import android.app.Activity;
import android.app.Instrumentation;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import com.niefigger.hub.bg.HandshakeSocket;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Standalone Android instrumentation, no tunnel, no peer traffic and no Hub data.
 * Uses real Network.bindSocket. The full VPN lab tests the live protect callback.
 */
public final class SocketTest extends Instrumentation {
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    private int checks;
    private void check(boolean pass) {
        ++checks;
        if (!pass) throw new AssertionError();
    }

    private void trial(Network network, ConnectivityManager cm, int type, int mode) throws Exception {
        FileDescriptor raw = Os.socket(OsConstants.AF_INET, type, 0);
        try (ParcelFileDescriptor fd = ParcelFileDescriptor.dup(raw)) {
            AtomicInteger protects = new AtomicInteger();
            AtomicInteger observations = new AtomicInteger();
            StringBuilder event = new StringBuilder();
            long generation = network.getNetworkHandle();
            try {
                long result = HandshakeSocket.bind(fd.getFd(), mode == 3 ? generation + 1 : 0,
                    network, cm, () -> observations.incrementAndGet() == 1 || mode != 2,
                    original -> {
                        check(original == fd.getFd());
                        protects.incrementAndGet();
                        return mode != 1;
                    }, event::append);
                check(mode == 0 && result == generation);
            } catch (IOException failure) {
                check(mode != 0 && event.toString().equals(failure.getMessage()));
            }
            String[] outcomes = {"READY result=OK", "PROTECT result=REJECTED",
                    "RECHECK result=CHANGED", "UNDERLAY result=CHANGED"};
            check(event.toString().equals("HD3 socket=" + outcomes[mode] + " errno=0"));
            check(protects.get() == (mode == 3 ? 0 : 1));
            check(OsConstants.S_ISSOCK(Os.fstat(fd.getFileDescriptor()).st_mode));
        } finally {
            Os.close(raw);
        }
    }

    private int fdCount() {
        String[] descriptors = new File("/proc/self/fd").list();
        if (descriptors == null) throw new AssertionError();
        return descriptors.length;
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        try {
            ConnectivityManager cm = getTargetContext().getSystemService(ConnectivityManager.class);
            Network network = null;
            for (int i = 0; i < 50 && network == null; ++i) {
                network = cm.getActiveNetwork();
                if (network == null) Thread.sleep(100);
            }
            check(network != null);
            for (int type : new int[]{OsConstants.SOCK_DGRAM, OsConstants.SOCK_STREAM}) {
                for (int mode = 0; mode < 4; ++mode) trial(network, cm, type, mode);
            }
            int baseline = fdCount();
            for (int i = 0; i < 32; ++i) trial(network, cm, OsConstants.SOCK_DGRAM, i % 4);
            // HD5 can hold both an existing helper and a new direct UDP
            // socket. A stale owner must not invalidate the fresh descriptor.
            FileDescriptor tcp = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_STREAM, 0);
            try {
                trial(network, cm, OsConstants.SOCK_DGRAM, 3);
                trial(network, cm, OsConstants.SOCK_DGRAM, 0);
                check(OsConstants.S_ISSOCK(Os.fstat(tcp).st_mode));
            } finally {
                Os.close(tcp);
            }
            check(fdCount() <= baseline + 1);
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            try (ParcelFileDescriptor read = pipe[0]; ParcelFileDescriptor write = pipe[1]) {
                try {
                    HandshakeSocket.bind(read.getFd(), 0, network, cm, () -> true,
                        fd -> { throw new AssertionError(); }, ignored -> {});
                    throw new AssertionError();
                } catch (IOException expected) {
                    check("HD3 socket=TYPE result=INVALID errno=0".equals(expected.getMessage()));
                    check(read.getFileDescriptor().valid() && write.getFileDescriptor().valid());
                }
            }
            report.putString("HD42", "PASS checks=" + checks);
            finish(Activity.RESULT_OK, report);
        } catch (Throwable failure) {
            String code = failure.getMessage();
            if (code == null || !code.matches("HD3 socket=[A-Z]+ result=[A-Z]+ errno=[0-9]{1,4}")) code = "";
            report.putString("HD42", "FAIL check=" + checks + " type=" + failure.getClass().getSimpleName() + " " + code);
            finish(Activity.RESULT_CANCELED, report);
        }
    }
}
