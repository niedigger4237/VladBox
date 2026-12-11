package com.niefigger.hub.subscription.http

import java.io.File

/** Resolve only the trusted Android application-storage parent. */
internal class SubscriptionIdentityPaths(parent: File) {
    private val root = parent.canonicalFile
    val directory: File get() = child("subscription-identity-v1")
    val lockFile: File get() = child("subscription-identity-v1.lock")

    private fun child(name: String): File {
        val path = File(root, name)
        check(path.canonicalFile == path.absoluteFile) { "Unexpected identity storage alias" }
        return path
    }
}
