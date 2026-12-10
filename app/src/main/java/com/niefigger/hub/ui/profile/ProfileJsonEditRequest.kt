package com.niefigger.hub.ui.profile

import com.niefigger.hub.fmt.AbstractBean
import java.lang.ref.WeakReference
import java.util.UUID

/** One parent-owned request; neither JSON nor credentials are sent in an Intent or Bundle. */
internal class ProfileJsonEditRequest private constructor(
    val kind: Kind, initial: String,
) {
    enum class Kind { CONFIG, OUTBOUND }

    val token: String = UUID.randomUUID().toString()
    var draft: String = initial
        private set
    var dirty: Boolean = false
        private set
    private var accepted: String? = null

    fun update(value: String) {
        if (draft != value) {
            draft = value
            dirty = true
        }
    }

    fun accept(formatted: String) {
        accepted = formatted
    }

    fun applyResult(token: String?, ok: Boolean, bean: AbstractBean): Boolean {
        if (!ok || token != this.token) return false
        val value = accepted ?: return false
        accepted = null
        when (kind) {
            Kind.CONFIG -> bean.customConfigJson = value
            Kind.OUTBOUND -> bean.customOutboundJson = value
        }
        return true
    }

    companion object {
        const val EXTRA_TOKEN = "profileJsonRequestToken"
        private val requests = mutableMapOf<String, WeakReference<ProfileJsonEditRequest>>()

        @Synchronized
        fun open(kind: Kind, initial: String): ProfileJsonEditRequest {
            requests.entries.removeAll { it.value.get() == null }
            return ProfileJsonEditRequest(kind, initial).also { requests[it.token] = WeakReference(it) }
        }

        @Synchronized
        fun find(token: String): ProfileJsonEditRequest? = requests[token]?.get()

        @Synchronized
        fun release(request: ProfileJsonEditRequest) {
            requests.remove(request.token)
        }
    }
}
