package com.storyglass.narration.ui.theme

enum class ThemeMode {
    DARK,
    LIGHT;

    companion object {
        fun parse(value: String?): ThemeMode = entries.firstOrNull { it.name == value } ?: DARK
    }
}
