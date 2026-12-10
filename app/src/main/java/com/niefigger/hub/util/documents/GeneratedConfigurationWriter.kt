package com.niefigger.hub.util.documents

import android.content.ContentResolver
import android.net.Uri

internal fun ContentResolver.writeGeneratedConfiguration(uri: Uri, text: String) {
    val bytes = text.toByteArray(Charsets.UTF_8)
    try {
        requireNotNull(openOutputStream(uri, "wt")).use { it.write(bytes) }
    } finally {
        bytes.fill(0)
    }
}
