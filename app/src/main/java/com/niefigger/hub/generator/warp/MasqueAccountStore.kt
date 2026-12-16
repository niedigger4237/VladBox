package com.niefigger.hub.generator.warp

/** Separate encrypted slot; never overwrite the WireGuard account. */
internal interface MasqueAccountStore {
    fun exists(): Boolean
    fun load(): MasqueAccount?
    fun save(account: MasqueAccount)
    fun clear()
}
