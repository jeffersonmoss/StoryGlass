package com.storyglass.narration.library

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.storyglass.narration.core.AuthorNames
import com.storyglass.narration.library.reviews.LibraryReviewViewModel

/** UI binding only; drafts and original conflict-check revisions belong to the Activity ViewModel. */
@Composable
fun LibraryReviewHost(model: LibraryReviewViewModel) {
    val editor = model.session ?: return
    if (editor.readFailed) {
        AlertDialog(onDismissRequest = model::close, title = { Text("Could not load notes") },
            text = { Text("Your saved notes have not been changed.") },
            confirmButton = { TextButton(onClick = { model.reload() }) { Text("Retry") } },
            dismissButton = { TextButton(onClick = model::close) { Text("Cancel") } })
    } else {
        LibraryReviewDialog(bookTitle = editor.origin.title,
            authorName = AuthorNames.parse(editor.origin.author).takeUnless { it.missing }?.displayName,
            bookText = editor.bookText, authorText = editor.authorText,
            loading = editor.loaded == null, saving = editor.saving, status = editor.status,
            onBookTextChange = model::editBook, onAuthorTextChange = model::editAuthor,
            onDismiss = model::close, onSave = { model.save() })
    }
    if (editor.conflict) {
        AlertDialog(onDismissRequest = model::keepDrafts, title = { Text("Notes changed") },
            text = { Text("Reload the latest saved notes? This will discard the unsaved drafts in both tabs.") },
            confirmButton = { TextButton(onClick = { model.reload() }) { Text("Reload latest") } },
            dismissButton = { TextButton(onClick = model::keepDrafts) { Text("Keep drafts") } })
    }
}
