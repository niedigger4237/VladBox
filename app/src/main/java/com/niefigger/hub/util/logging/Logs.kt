package com.niefigger.hub.util.logging

import libcore.Libcore

object Logs {

    private fun emit(line: String) = Libcore.hubLogPrintln(LogRedactor.text(line))

    /** Typed, already sanitized generator events join the existing Hub log. */
    internal fun generator(source: GeneratorLogPolicy.Source, event: String, detail: String) {
        // Diagnostics failure must never fail a registration or conversion.
        runCatching { emit(GeneratorLogPolicy.format(source, event, detail)) }
    }


    private fun mkTag(): String {
        val stackTrace = Thread.currentThread().stackTrace
        return stackTrace[4].className.substringAfterLast(".")
    }

    // level int use logrus.go

    fun d(message: String) {
        emit("[Debug] [${mkTag()}] $message")
    }

    fun d(message: String, exception: Throwable) {
        emit("[Debug] [${mkTag()}] $message" + "\n" + exception.stackTraceToString())
    }

    fun i(message: String) {
        emit("[Info] [${mkTag()}] $message")
    }

    fun i(message: String, exception: Throwable) {
        emit("[Info] [${mkTag()}] $message" + "\n" + exception.stackTraceToString())
    }

    fun w(message: String) {
        emit("[Warning] [${mkTag()}] $message")
    }

    fun w(message: String, exception: Throwable) {
        emit("[Warning] [${mkTag()}] $message" + "\n" + exception.stackTraceToString())
    }

    fun w(exception: Throwable) {
        emit("[Warning] [${mkTag()}] " + exception.stackTraceToString())
    }

    fun e(message: String) {
        emit("[Error] [${mkTag()}] $message")
    }

    fun e(message: String, exception: Throwable) {
        emit("[Error] [${mkTag()}] $message" + "\n" + exception.stackTraceToString())
    }

    fun e(exception: Throwable) {
        emit("[Error] [${mkTag()}] " + exception.stackTraceToString())
    }

}
