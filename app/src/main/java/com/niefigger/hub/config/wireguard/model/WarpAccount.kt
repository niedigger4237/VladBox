package com.niefigger.hub.config.wireguard.model

// Do not use a data class: its generated toString would expose the private key.
internal class WarpAccount(val privateKey: String, val peerPublicKey: String,
              val ipv4: String, val ipv6: String)
