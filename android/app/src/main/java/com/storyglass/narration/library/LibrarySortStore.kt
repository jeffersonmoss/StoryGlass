package com.storyglass.narration.library

import android.content.Context

class LibrarySortStore(context: Context) {
    private val preferences = context.getSharedPreferences("library_sort_v1", Context.MODE_PRIVATE)
    fun load(): LibrarySort = LibrarySort.fromStored(preferences.getString("order", null))
    fun save(sort: LibrarySort) { preferences.edit().putString("order", sort.name).apply() }
}
