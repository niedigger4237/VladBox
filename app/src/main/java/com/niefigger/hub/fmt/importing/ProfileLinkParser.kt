package com.niefigger.hub.fmt.importing

import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.http.parseHttp
import com.niefigger.hub.fmt.hysteria.parseHysteria1
import com.niefigger.hub.fmt.hysteria.parseHysteria2
import com.niefigger.hub.fmt.mieru.parseMieruSimple
import com.niefigger.hub.fmt.naive.parseNaive
import com.niefigger.hub.fmt.parseUniversal
import com.niefigger.hub.fmt.shadowsocks.parseShadowsocks
import com.niefigger.hub.fmt.socks.parseSOCKS
import com.niefigger.hub.fmt.trojan.parseTrojan
import com.niefigger.hub.fmt.tuic.parseTuic
import com.niefigger.hub.fmt.trojan_go.parseTrojanGo
import com.niefigger.hub.fmt.v2ray.parseV2Ray
import com.niefigger.hub.fmt.anytls.parseAnytls
import com.niefigger.hub.subscription.resolve.SubscriptionImportClassifier

class SubscriptionFoundException(val link: String) : RuntimeException()

suspend fun parseProxies(text: String): List<AbstractBean> {
    val linksByLine = text.lineSequence().map { it.trim().removePrefix("\uFEFF").trim() }
        .filter { it.isNotEmpty() }.toList()
    val links = linksByLine.flatMap { it.split(Regex("[ \\t]+")) }

    val entities = ArrayList<AbstractBean>()
    val entitiesByLine = ArrayList<AbstractBean>()

    fun String.parseLink(entities: ArrayList<AbstractBean>) {
        if (SubscriptionImportClassifier.isExplicitSubscription(this)) {
            throw SubscriptionFoundException(this)
        }

        if (startsWith("sn://")) {
            runCatching {
                entities.add(parseUniversal(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("socks://") || startsWith("socks4://") || startsWith("socks4a://") || startsWith(
                "socks5://"
            )
        ) {
            runCatching {
                entities.add(parseSOCKS(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (matches("(http|https)://.*".toRegex())) {
            runCatching {
                entities.add(parseHttp(this))
            }.onFailure {
                // HTTP proxy parsing can include credentials in its exception.
                // A subscription candidate is normal here, not a loggable error.
                throw SubscriptionFoundException(SubscriptionImportClassifier.wrapHttpCandidate(this))
            }
        } else if (startsWith("vmess://")) {
            runCatching {
                entities.add(parseV2Ray(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("vless://", ignoreCase = true)) {
            runCatching {
                entities.add(parseV2Ray(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("trojan://")) {
            runCatching {
                entities.add(parseTrojan(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("trojan-go://")) {
            runCatching {
                entities.add(parseTrojanGo(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("ss://")) {
            runCatching {
                entities.add(parseShadowsocks(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("mierus://")) {
            runCatching {
                entities.add(parseMieruSimple(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("naive+")) {
            runCatching {
                entities.add(parseNaive(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("hysteria://")) {
            runCatching {
                entities.add(parseHysteria1(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("hysteria2://") || startsWith("hy2://")) {
            runCatching {
                entities.add(parseHysteria2(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("tuic://")) {
            runCatching {
                entities.add(parseTuic(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        } else if (startsWith("anytls://")) {
            runCatching {
                entities.add(parseAnytls(this))
            }.onFailure {
                Logs.w("Invalid profile link")
            }
        }
    }

    for (link in links) {
        link.parseLink(entities)
    }
    for (link in linksByLine) {
        link.parseLink(entitiesByLine)
    }
    // The former equality loop did not affect the chosen list and serialized
    // every imported bean twice. Preserve full-line names on equal counts.
    return (if (entities.size > entitiesByLine.size) entities else entitiesByLine)
        .onEach { it.initializeDefaultValues() }
}
