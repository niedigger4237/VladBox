import libcore.BoxInstance;
import libcore.Libcore;
import libcore.LocalDNSTransport;
import libcore.ExchangeContext;
import libcore.BoxPlatformInterface;
import libcore.HubPlatformInterface;
import libcore.NFMasqueSessionStatus;
import libcore.NFWireGuardSessionStatus;

// Compile against generated classes.jar, never load Android JNI on the host.
// Keep the service and resolver signatures checked by the actual Java compiler.
final class NfCoreApiContract {
    static void applicationBridge(HubPlatformInterface hub, BoxPlatformInterface platform,
                                  LocalDNSTransport dns) throws Exception {
        Libcore.initCore("com.niefigger.hub:bg", "/cache/", "/internal/", "/external/",
                         50, true, hub, platform, dns);
        hub.useOfficialAssets();
        Libcore.hubLogPrintln("ABI contract");
        Libcore.hubLogClear();
    }

    static void service(String json, LocalDNSTransport dns) throws Exception {
        BoxInstance box = Libcore.newSingBoxInstance(json, dns);
        box.start();
        box.setAsMain();
        box.sleep();
        box.wake();
        boolean selected = box.selectOutbound("proxy");
        int latency = Libcore.urlTest(box, "https://example.test", 1000);
        box.setV2rayStats("proxy");
        long count = box.queryStats("proxy", "uplink");
        box.refreshNetwork();
        box.refreshNetworkForAndroid("network", "wlan0", true);
        box.notifyUnderlayRestored();
        Libcore.resetAllConnections(true);
        box.close();
    }

    // Compile-only: never call this fixture or load Android JNI on the host.
    static void sessionDiagnostics(BoxInstance box) {
        NFMasqueSessionStatus m = box.getNFMasqueSessionStatus("local-masque");
        String masqueState = m.getState();
        int httpMajor = m.getHTTPMajor();
        long publishedAt = m.getPublishedAtMillis();
        long retryAt = m.getRetryAtMillis();
        int failures = m.getConsecutiveSetupFailures();

        NFWireGuardSessionStatus w = box.getNFWireGuardSessionStatus("local-wireguard");
        String status = w.getStatus();
        boolean transportReady = w.getTransportReady();
        String deviceState = w.getDeviceState();
        long peers = w.getPeerCount();
        long none = w.getNone();
        long handshaking = w.getHandshaking();
        long established = w.getEstablished();
        long expired = w.getExpired();
        long unknown = w.getUnknown();
    }

    static void resolver(LocalDNSTransport dns, ExchangeContext ctx) throws Exception {
        boolean raw = dns.raw();
        long handle = dns.networkHandle();
        dns.exchange(ctx, new byte[0]);
        dns.lookup(ctx, "ip4", "example.test");
        ctx.onCancel(() -> {});
        ctx.rawSuccess(new byte[0]);
        ctx.success("127.0.0.1");
        ctx.errorCode(3);
        ctx.errnoCode(101);
    }

    static void platform(BoxPlatformInterface platform) throws Exception {
        platform.autoDetectInterfaceControl(1);
        platform.bindAndroidWireGuardSocket(1);
        long fd = platform.openTun("{}", "{}");
        int owner = platform.findConnectionOwner(6, "127.0.0.1", 1, "127.0.0.1", 2);
        String packageName = platform.packageNameByUid(owner);
        int uid = platform.uidByPackageName(packageName);
        String wifi = platform.wifiState();
    }
}
