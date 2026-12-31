package com.dnt.hyperos4viethoa.shizuku

import com.dnt.hyperos4viethoa.IShellService
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

class ShellUserService : IShellService.Stub() {
    override fun destroy() {
        exitProcess(0)
    }

    override fun runCommand(command: String?): String {
        if (command.isNullOrBlank()) return ""
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val stdout = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val stderr = BufferedReader(InputStreamReader(process.errorStream)).use { it.readText() }
            val code = process.waitFor()
            if (stderr.isNotBlank() && stdout.isBlank()) {
                "[exit=$code] $stderr".trim()
            } else if (stderr.isNotBlank()) {
                "$stdout\n$stderr".trim()
            } else {
                stdout.trim()
            }
        } catch (e: Exception) {
            "ERROR: ${e.message}"
        }
    }
}
