package com.niefigger.hub.generator.warp

/** Splits text into argv without invoking a shell or interpreting escapes for ByeDPI. */
internal object DpiStrategyArguments {
    // Match warp_dpi_arguments.h before crossing JNI.
    private const val MAX_ARGS = 256
    private const val MAX_TOKEN = 2048
    private const val MAX_BYTES = 16384

    fun customTokens(raw: String): List<String> = tokenize(raw).also { tokens ->
        require(tokens.isNotEmpty()) { "Enter at least one argument." }
        require(tokens.size <= MAX_ARGS) { "Too many arguments (maximum 256)." }
        require(tokens.all { it.isNotEmpty() && it.length <= MAX_TOKEN }) {
            "An argument is empty or exceeds 2048 bytes."
        }
        // ASCII-only tokenizer, so characters equal bytes. Include native NULs.
        require(tokens.sumOf { it.length + 1 } <= MAX_BYTES) {
            "The strategy exceeds the 16 KiB argument limit."
        }
    }

    fun tokenize(raw: String): List<String> {
        require(raw.length <= 16384) { "The strategy exceeds the 16 KiB input limit." }
        val tokens = mutableListOf<String>()
        val token = StringBuilder()
        var quote: Char? = null
        var started = false
        for (char in raw) {
            require(char in ' '..'~' || char == '\t' || char == '\n' || char == '\r') {
                "Use ASCII characters in strategy arguments."
            }
            when {
                quote == char -> quote = null
                quote != null -> token.append(char)
                char == '"' || char == '\'' -> {
                    quote = char
                    started = true
                }
                char.isWhitespace() -> if (started) {
                    tokens.add(token.toString())
                    token.clear()
                    started = false
                }
                else -> {
                    started = true
                    token.append(char)
                }
            }
        }
        require(quote == null) { "Close the quoted argument." }
        if (started) tokens.add(token.toString())
        return tokens
    }
}
