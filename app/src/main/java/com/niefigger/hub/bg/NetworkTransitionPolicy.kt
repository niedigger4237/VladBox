package com.niefigger.hub.bg

/** Classify verified upstream observations without owning session state or performing network I/O. */
internal object NetworkTransitionPolicy {
    fun lossStarted(previous: Any?, lost: Boolean): Boolean =
        previous != null && !lost

    fun validationRegained(
        oldNetwork: Any?, network: Any, oldName: String?, name: String,
        restored: Boolean, previousValidated: Boolean?, validated: Boolean?,
    ): Boolean =
        oldNetwork == network && oldName == name && !restored &&
            previousValidated == false && validated == true

    fun physicalChanged(
        oldNetwork: Any?, network: Any, oldName: String?, name: String, restored: Boolean,
    ): Boolean =
        oldNetwork != null && (restored || oldNetwork != network || oldName != name)
}
