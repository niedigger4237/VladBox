package com.niefigger.hub.net

import android.net.DnsResolver
import android.net.Network
import android.os.CancellationSignal
import android.system.ErrnoException
import com.niefigger.hub.util.logging.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import libcore.ExchangeContext
import libcore.LocalDNSTransport
import java.net.InetAddress

object LocalResolverImpl : LocalDNSTransport {

    override fun raw(): Boolean = true

    // The listener tracks a physical network. Before discovery or after a
    // loss, only an explicitly verified non-VPN default may be used.
    // Never pass an unspecified network to Android's resolver.
    private fun physicalNetwork(): Network? =
        com.niefigger.hub.bg.VpnDnsCacheNetwork.physicalNetwork()

    override fun networkHandle(): Long = physicalNetwork()?.networkHandle ?: 0

    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        val upstream = physicalNetwork()
        if (upstream == null) {
            ctx.errnoCode(android.system.OsConstants.ENETUNREACH)
            return
        }
        val signal = CancellationSignal()
        ctx.onCancel(signal::cancel)

        val callback = object : DnsResolver.Callback<ByteArray> {
            override fun onAnswer(answer: ByteArray, rcode: Int) {
                ctx.rawSuccess(answer)
            }

            override fun onError(error: DnsResolver.DnsException) {
                val cause = error.cause
                if (cause is ErrnoException) {
                    ctx.errnoCode(cause.errno)
                } else {
                    Logs.w(error)
                    ctx.errnoCode(114514)
                }
            }
        }

        DnsResolver.getInstance().rawQuery(
            upstream,
            message,
            DnsResolver.FLAG_NO_RETRY,
            Dispatchers.IO.asExecutor(),
            signal,
            callback
        )
    }

    override fun lookup(ctx: ExchangeContext, network: String, domain: String) {
        val upstream = physicalNetwork()
        if (upstream == null) {
            ctx.errnoCode(android.system.OsConstants.ENETUNREACH)
            return
        }
        val signal = CancellationSignal()
        ctx.onCancel(signal::cancel)

        val callback = object : DnsResolver.Callback<Collection<InetAddress>> {
            override fun onAnswer(answer: Collection<InetAddress>, rcode: Int) {
                try {
                    if (rcode == 0) {
                        ctx.success(answer.mapNotNull { it.hostAddress }.joinToString("\n"))
                    } else {
                        ctx.errorCode(rcode)
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    ctx.errnoCode(114514)
                }
            }

            override fun onError(error: DnsResolver.DnsException) {
                try {
                    val cause = error.cause
                    if (cause is ErrnoException) {
                        ctx.errnoCode(cause.errno)
                    } else {
                        Logs.w(error)
                        ctx.errnoCode(114514)
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    ctx.errnoCode(114514)
                }
            }
        }

        val type = when {
            network.endsWith("4") -> DnsResolver.TYPE_A
            network.endsWith("6") -> DnsResolver.TYPE_AAAA
            else -> null
        }
        if (type != null) {
            DnsResolver.getInstance().query(
                upstream,
                domain,
                type,
                DnsResolver.FLAG_NO_RETRY,
                Dispatchers.IO.asExecutor(),
                signal,
                callback
            )
        } else {
            DnsResolver.getInstance().query(
                upstream,
                domain,
                DnsResolver.FLAG_NO_RETRY,
                Dispatchers.IO.asExecutor(),
                signal,
                callback
            )
        }
    }
}
