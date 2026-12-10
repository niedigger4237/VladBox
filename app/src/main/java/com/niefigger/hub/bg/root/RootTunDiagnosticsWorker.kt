package com.niefigger.hub.bg.root

import com.niefigger.hub.bg.root.RootDaemon.TUN_DEVICE
import com.niefigger.hub.util.logging.Logs

/** Build the existing bounded diagnostic worker; RootDaemon retains its thread handle. */
internal fun createRootTunDiagnostics(names: List<String>, ipv6: Boolean, isCurrent: (Thread) -> Boolean): Thread =
    Thread({
        val self = Thread.currentThread()
        fun active() = !self.isInterrupted && isCurrent(self)
        fun capture(label: String, command: String) {
            if (!active()) return
            // Each command has its own bound and reports failure separately.
            val result = RootShell.run(command, timeoutMs = 4000L)
            if (!active()) return
            Logs.i("ROOT TUN diagnostic [$label] rc=${result.code}")
            val redactor = com.niefigger.hub.util.logging.LogRedactor.Stream()
            result.out.lineSequence().take(180).forEach { line ->
                val safe = redactor.redact(line)
                if (active() && line.isNotBlank()) Logs.i("ROOT TUN diagnostic [$label] ${safe.take(1000)}")
            }
            if (result.out.lineSequence().count() > 180) Logs.i("ROOT TUN diagnostic [$label] output truncated")
            if (result.err.isNotBlank()) Logs.w("ROOT TUN diagnostic [$label] ${result.err.take(500)}")
        }
        try {
            if (!active()) return@Thread
            Logs.i("ROOT TUN diagnostic: begin downstream=$names")
            fun hotspotState(label: String) {
                capture("$label links", "ip -o link show | sed -E 's/([[:xdigit:]]{2}:){5}[[:xdigit:]]{2}/[MAC]/g'")
                capture("$label addresses", "ip -4 -o addr show")
                capture("$label tether", "dumpsys tethering | grep -iE 'TetheredState|AvailableState|UnavailableState|LocalHotspotState|Tether state:|offload.*(started|stopped|enabled|disabled)' | head -n 60")
                capture("$label Wi-Fi events", "logcat -d -t 1500 -v brief -s SoftApManager WifiNative IpServer DhcpServer DhcpClient 2>/dev/null | grep -iE 'state|fail|disconnect|connect|DHCP|interface|lease' | sed -E 's/([[:xdigit:]]{2}:){5}[[:xdigit:]]{2}/[MAC]/g' | grep -ivE 'ssid|password|passphrase|credential|preSharedKey' | tail -n 40")
            }
            hotspotState("initial")
            capture("forwarding", "echo ip_forward; cat /proc/sys/net/ipv4/ip_forward; echo rp_filter; cat /proc/sys/net/ipv4/conf/all/rp_filter; echo tether_offload_disabled; settings get global tether_offload_disabled")
            capture("IPv4 rules", "ip -4 rule show")
            capture("IPv4 routes", "ip -4 route show table all")
            if (ipv6) {
                capture("IPv6 rules", "ip -6 rule show")
                capture("IPv6 routes", "ip -6 route show table all")
            }
            capture("filter", "iptables -w 1 -t filter -L -n -v -x")
            capture("nat", "iptables -w 1 -t nat -L -n -v -x")
            capture("mangle", "iptables -w 1 -t mangle -L -n -v -x")
            capture("offload", "dumpsys tethering | grep -iE 'offload|TetheredState|LocalHotspotState|current upstream' | head -n 80")
            for (name in names) {
                val dev = RootShell.q(name)
                capture("$name TC ingress", "tc -s filter show dev $dev ingress")
                capture("$name TC egress", "tc -s filter show dev $dev egress")
                capture("$name client routes", "ip -4 neigh show dev $dev | awk '/lladdr/ {print \$1}' | head -n 8 | while read -r client; do echo client=\$client; ip -4 route get 1.1.1.1 from \"\$client\" iif $dev; ip -4 route get \"\$client\"; done")
            }
            val devices = names + TUN_DEVICE
            repeat(2) { index ->
                if (!active()) return@Thread
                for (name in devices) {
                    val dev = RootShell.q(name)
                    capture("counters ${index + 1} $name", "ip -s link show dev $dev | sed '/link\\//d'")
                }
                if (index == 0) Thread.sleep(5000L)
            }
            hotspotState("after traffic")
            if (active()) Logs.i("ROOT TUN diagnostic: complete")
        } catch (_: InterruptedException) {
            // Normal service shutdown.
        } catch (e: Exception) {
            if (active()) Logs.w("ROOT TUN diagnostic failed: ${e.javaClass.simpleName}")
        }
    }, "root-tun-diagnostics").apply { isDaemon = true }
