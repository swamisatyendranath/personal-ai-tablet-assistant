package com.sanatan.tabletassistant

import android.os.Process

class ShizukuCommandService : IShizukuCommandService.Stub() {
    override fun runCommand(command: String?): String {
        if (command.isNullOrBlank()) return "-1\nEmpty command"
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val code = process.waitFor()
            "$code\n${output.take(3500)}"
        } catch (e: Exception) {
            "-1\n${e.localizedMessage ?: e.javaClass.simpleName}"
        }
    }

    override fun destroy() {
        Process.killProcess(Process.myPid())
    }
}
