package com.storyglass.narration.ui.theme

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

interface ThemeModePersistence {
    fun read(): ThemeMode
    fun write(mode: ThemeMode): Boolean
}

class ThemeModeStore(context: Context) : ThemeModePersistence {
    private val file = File(context.noBackupFilesDir, FILE_NAME)

    override fun read(): ThemeMode = runCatching {
        val value = file.readText(Charsets.US_ASCII)
        require(value == ThemeMode.DARK.name || value == ThemeMode.LIGHT.name)
        ThemeMode.parse(value)
    }.getOrDefault(ThemeMode.DARK)

    override fun write(mode: ThemeMode): Boolean = runCatching {
        val temporary = File(file.parentFile, ".${file.name}.partial")
        temporary.writeText(mode.name, Charsets.US_ASCII)
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    }.getOrDefault(false)

    fun isPrivate(context: Context): Boolean =
        file.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator)

    companion object { const val FILE_NAME = "theme-mode-v1.txt" }
}
