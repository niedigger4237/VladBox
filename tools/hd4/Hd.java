package org.nf;

import android.app.Activity;
import android.content.Intent;
import android.net.*;
import android.os.*;
import android.util.Log;
import go.Seq;
import libcore.*;

import java.io.*;
import java.net.*;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/** Disposable AVD application using the actual Preview AAR in its own UID. */
public final class Hd extends VpnService {
    public static final class Start extends Activity {
        public void onCreate(Bundle saved) {
            super.onCreate(saved);
            Intent consent = VpnService.prepare(this);
            if (consent == null) startService(new Intent(this, Hd.class));
            else startActivityForResult(consent, 1);
        }

        protected void onActivityResult(int code, int result, Intent data) {
            super.onActivityResult(code, result, data);
            if (code == 1 && result == RESULT_OK && VpnService.prepare(this) == null)
                startService(new Intent(this, Hd.class));
            else Log.e("HD4", "FAIL consent");
        }
    }

    private Network physical;
    private ConnectivityManager cm;
    private ParcelFileDescriptor tun;
    private final AtomicInteger protectedSockets = new AtomicInteger();
    private final AtomicInteger systemDNS = new AtomicInteger();
    private final AtomicInteger otherSockets = new AtomicInteger();

    private boolean valid() {
        NetworkCapabilities c = cm.getNetworkCapabilities(physical);
        return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    private long control(int fd, long expected) throws Exception {
        Log.i("HD4","control");
        long generation = physical.getNetworkHandle();
        if (!valid() || (expected != 0 && expected != generation)) throw new IOException();
        try (ParcelFileDescriptor copy = ParcelFileDescriptor.fromFd(fd)) {
            physical.bindSocket(copy.getFileDescriptor());
        }
        Log.i("HD4","bound");
        if (!protect(fd) || !valid()) throw new IOException();
        Log.i("HD4","protected");
        protectedSockets.incrementAndGet();
        return generation;
    }

    private long openTun() throws Exception {
        if (tun != null) throw new IOException();
        tun = new Builder().setSession("HD4").setMtu(1408)
            .addAllowedApplication(getPackageName()).addAddress("10.90.0.1", 28)
            .addRoute("0.0.0.0", 0).addDnsServer("10.90.0.2")
            .setUnderlyingNetworks(new Network[]{physical}).establish();
        if (tun == null) throw new IOException();
        Log.i("HD4", "tun_open");
        return tun.getFd();
    }

    private <T> T callbacks(Class<T> type) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class[]{type},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "bindHandshakeDetourSocket": Log.i("HD4","bind_request"); return control((int)args[0], (long)args[1]);
                    case "openTun": return openTun();
                    case "autoDetectInterfaceControl": case "bindAndroidWireGuardSocket":
                        otherSockets.incrementAndGet(); throw new IOException();
                    case "lookup": case "exchange":
                        systemDNS.incrementAndGet(); throw new IOException();
                    case "toString": return "HD4";
                    case "hashCode": return System.identityHashCode(proxy);
                    case "equals": return proxy == args[0];
                }
                if (method.getReturnType() == boolean.class) return false;
                if (method.getReturnType() == int.class) return 0;
                if (method.getReturnType() == long.class) return 0L;
                if (method.getReturnType() == String.class) return "";
                return null;
            }));
    }

    private static void checkDNS() throws Exception {
        byte[] q = {3, 42, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 3, 'h','d','4', 7, 'i','n','v','a','l','i','d', 0, 0,1,0,1};
        try (DatagramSocket d = new DatagramSocket()) {
            d.setSoTimeout(3500);
            d.connect(InetAddress.getByName("10.90.0.2"), 53);
            d.send(new DatagramPacket(q, q.length));
            byte[] b = new byte[512];
            DatagramPacket r = new DatagramPacket(b, b.length);
            d.receive(r);
            if (r.getLength() < q.length || b[0]!=q[0] || b[1]!=q[1] || (b[2]&128)==0 || (b[3]&15)!=3)
                throw new IOException();
        }
        Log.i("HD4","dns_in_tun");
    }

    private static void checkTCP() throws Exception {
        try (Socket c = new Socket()) {
            c.connect(new InetSocketAddress("10.80.0.2",18888), 5000);
            c.setSoTimeout(4000);
            byte[] a = new byte[1024], b = new byte[1024];
            Arrays.fill(a, (byte)79);
            c.getOutputStream().write(a);
            new DataInputStream(c.getInputStream()).readFully(b);
            if (!Arrays.equals(a, b)) throw new IOException();
        }
        Log.i("HD4", "tcp_in_tun");
    }

    private void trial(int index, LocalDNSTransport dns) throws Exception {
        try (InputStream f = getAssets().open("profile" + index)) {
            byte[] cfg = new byte[8192];
            int n = f.available();
            if (n<=0 || n>cfg.length) throw new IOException();
            new DataInputStream(f).readFully(cfg,0,n);
            Log.i("HD4", "create=" + index);
            int before = protectedSockets.get();
            BoxInstance b = Libcore.newSingBoxInstance(new String(cfg,0,n,"UTF-8"),dns);
            Log.i("HD4", "start");
            try {
                try {
                    b.start();
                } catch (Exception failure) {
                    if (index != 2 || protectedSockets.get() != before + 2) throw failure;
                    Log.i("HD4", "direct_refused");
                    return;
                }
                if (index == 2 || protectedSockets.get() != before + 2 || tun == null) throw new IOException();
                Log.i("HD4", "started");
                Thread.sleep(2800);
                checkDNS();
                checkTCP();
                try {
                    b.refreshNetworkForAndroid("changed", "vpn", true);
                    throw new IOException("missing restart signal");
                } catch (Exception stopped) {
                    String reason = String.valueOf(stopped.getMessage());
                    for (String k : new String[] {"null","panic","runtime error","nil pointer","network changed",
                            "context canceled","deadline","box.","restart","invalid","interface","failed","HD3",
                            "closed","topology","coordinated","recovery","unavailable","not ready","deadline",
                            "outbound","handshake detour","not initialized","native","endpoint","dns","Error",
                            "interrupt","timeout","cancel","not running","unsupported","busy","generation"}) {
                        if (reason.contains(k)) Log.i("HD4","reason="+k);
                    }
                    Log.i("HD4", "exception="+stopped.getClass().getSimpleName()+" length="+reason.length());
                    if (!reason.contains("handshake detour: network changed, restart required")) throw stopped;
                }
                NetworkCapabilities vpn = cm.getNetworkCapabilities(cm.getActiveNetwork());
                if (vpn == null || !vpn.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) throw new IOException();
                // A SYN accepted locally by gVisor is not an authenticated reply.
                // Expect no bytes back, no new bind, no automatic recovery.
                int reply = -1;
                try (Socket c = new Socket()) {
                    c.connect(new InetSocketAddress("10.80.0.2",18888), 1200);
                    c.setSoTimeout(1200);
                    c.getOutputStream().write(new byte[1024]);
                    reply = c.getInputStream().read();
                } catch (IOException expected) { /* refusal, reset or timeout */ }
                if (reply != -1 || protectedSockets.get() != before + 2) throw new IOException();
                Log.i("HD4", "reset_closed_vpn_retained");
            } finally {
                b.close();
                if (tun != null) tun.close();
                tun = null;
                Log.i("HD4", "closed");
            }
        }
    }

    private void evidence(Throwable failure) {
        // Only fixed diagnostic tokens may leave the isolated device.
        String text = String.valueOf(failure.getMessage());
        File log = new File(getCacheDir(), "niefigger.log");
        if (log.isFile() && log.length() < 256 * 1024) {
            try { text += new String(java.nio.file.Files.readAllBytes(log.toPath()), "UTF-8"); }
            catch (Exception ignored) {}
        }
        for (String key : new String[]{"WARP_CONNECT","WG_HANDSHAKE","WG_AUTHENTICATED","DIRECT_PROBE",
                "DIRECT_ACTIVE","MASQUE_TEARDOWN","NETWORK_CHANGED","acquire MASQUE","helper proof",
                "outbound connection","connection refused","timed out","unreachable","failed to connect","error",
                "context deadline exceeded","setup wireguard","bind","socket binding","unexpected MASQUE",
                "missing VPN","timeout","failed to load","failed to start","dial","interface","unsupported",
                "not supported","invalid","permission","no route","masque","server name","rejected",
                "handshake detour","not initialized","not available","credentials","TLS","start endpoint",
                "udp","unknown field","blocked","closed","no such","not ready","no available","network is unreachable"}) {
            if (text.contains(key)) Log.i("HD4","found="+key);
        }
    }

    private void exercise() {
        try {
            cm = getSystemService(ConnectivityManager.class);
            physical = cm.getActiveNetwork();
            if (physical == null || !valid()) throw new IOException();
            Seq.setContext(this);
            if (!Libcore.handshakeDetourSupported()) throw new IOException();
            LocalDNSTransport dns = callbacks(LocalDNSTransport.class);
            String dir = getFilesDir().getAbsolutePath()+"/";
            Libcore.initCore("org.nf:bg",getCacheDir().getAbsolutePath()+"/",dir,dir,128,true,
                callbacks(HubPlatformInterface.class),callbacks(BoxPlatformInterface.class),dns);
            int failures = 0;
            for (int i=0; i<3; i++) {
                try {
                    trial(i, dns);
                } catch (Exception error) {
                    failures++;
                    for (StackTraceElement frame : error.getStackTrace())
                        if (frame.getClassName().startsWith("org.nf."))
                            Log.i("HD4", "where=" + frame.getLineNumber());
                    evidence(error);
                    Log.i("HD4", "trial_failed="+i+" protected="+protectedSockets.get());
                }
            }
            if (failures > 0) throw new IOException();
            if (systemDNS.get()!=0 || otherSockets.get()!=0) throw new IOException();
            Log.i("HD4","PASS protected=6 system_dns=0 other_sockets=0");
        } catch (Throwable e) {
            // No exception messages, profiles, credentials or packet bodies.
            evidence(e);
            StringBuilder frames = new StringBuilder();
            for (StackTraceElement frame: e.getStackTrace())
                if (frame.getClassName().startsWith("org.nf.")) frames.append(" ").append(frame.getLineNumber());
            Log.e("HD4","FAIL " + e.getClass().getSimpleName()+frames+" protected="+protectedSockets.get()+
                " other="+otherSockets.get()+" system_dns="+systemDNS.get());
        } finally { stopSelf(); }
    }

    public int onStartCommand(Intent i, int flags, int id) {
        if (id == 1) new Thread(this::exercise).start();
        return START_NOT_STICKY;
    }
}
