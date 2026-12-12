package com.niefigger.hub.fmt.internal

/** Local display reference only. Never serialize member credentials into ProxyEntity. */
internal class UserAutoSelectRef(private val owner: String) : InternalBean() {
    init {
        initializeDefaultValues()
        name = "Auto Select"
        serverAddress = ""
        serverPort = 0
    }

    override fun clone() = UserAutoSelectRef(owner)
    override fun serialize(output: com.esotericsoftware.kryo.io.ByteBufferOutput) {
        output.writeString(owner)
    }

    override fun deserialize(input: com.esotericsoftware.kryo.io.ByteBufferInput) {
        error("Local selection reference only")
    }
}
