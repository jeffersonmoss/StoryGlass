package com.storyglass.narration.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties

private const val DIALOG_TAG = "library-review-dialog"
private const val BOOK_TAB_TAG = "library-review-book-tab"
private const val AUTHOR_TAB_TAG = "library-review-author-tab"
private const val TEXT_TAG = "library-review-text"
private const val SAVE_TAG = "library-review-save"
private const val CANCEL_TAG = "library-review-cancel"
private const val STATUS_TAG = "library-review-status"

/**
 * UI-only review editor. Both drafts are owned by the caller, so switching tabs never loses
 * text. The field is a plain multiline text field: keyboard dictation works through the IME and
 * no recognizer or permission is involved. Nothing here dismisses itself; status stays visible
 * until the caller changes it.
 */
@Composable
fun LibraryReviewDialog(
    bookTitle: String,
    authorName: String?,
    bookText: String,
    authorText: String,
    loading: Boolean,
    saving: Boolean,
    status: String?,
    onBookTextChange: (String) -> Unit,
    onAuthorTextChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    // Default tab is Book. An Author choice survives rotation but falls back when no author exists.
    var authorTab by rememberSaveable { mutableStateOf(false) }
    val authorAvailable = authorName != null
    val onAuthor = authorTab && authorAvailable
    val busy = loading || saving
    val primary = MaterialTheme.colorScheme.primary

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        modifier = Modifier.testTag(DIALOG_TAG),
        properties = DialogProperties(dismissOnBackPress = !saving, dismissOnClickOutside = !saving),
        title = {
            Column {
                Text(
                    "Review",
                    fontFamily = FontFamily.Serif,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    if (onAuthor) authorName.orEmpty() else bookTitle,
                    fontFamily = FontFamily.Serif,
                    fontStyle = FontStyle.Italic,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TabRow(
                    selectedTabIndex = if (onAuthor) 0 else 1,
                    containerColor = Color.Transparent,
                    contentColor = primary
                ) {
                    Tab(
                        selected = onAuthor,
                        onClick = { authorTab = true },
                        enabled = authorAvailable && !saving,
                        modifier = Modifier.testTag(AUTHOR_TAB_TAG),
                        text = { ReviewTabLabel("Author", onAuthor) }
                    )
                    Tab(
                        selected = !onAuthor,
                        onClick = { authorTab = false },
                        enabled = !saving,
                        modifier = Modifier.testTag(BOOK_TAB_TAG),
                        text = { ReviewTabLabel("Book", !onAuthor) }
                    )
                }
                Spacer(Modifier.size(12.dp))
                if (loading) {
                    Row(
                        modifier = Modifier.padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Loading notes",
                            fontFamily = FontFamily.Serif,
                            fontStyle = FontStyle.Italic,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                key(onAuthor) {
                    OutlinedTextField(
                        value = if (onAuthor) authorText else bookText,
                        onValueChange = if (onAuthor) onAuthorTextChange else onBookTextChange,
                        enabled = !busy,
                        placeholder = {
                            Text(
                                "Type or dictate your notes",
                                fontFamily = FontFamily.Serif,
                                fontStyle = FontStyle.Italic
                            )
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Serif),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 160.dp, max = 320.dp)
                            .testTag(TEXT_TAG)
                    )
                }
                if (!status.isNullOrBlank()) {
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .testTag(STATUS_TAG)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onSave,
                enabled = !busy,
                modifier = Modifier.testTag(SAVE_TAG)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (saving) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    Text("Save", fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !saving,
                modifier = Modifier.testTag(CANCEL_TAG)
            ) {
                Text("Cancel", fontFamily = FontFamily.Serif)
            }
        }
    )
}

@Composable
private fun ReviewTabLabel(label: String, isSelected: Boolean) {
    Text(
        label,
        fontFamily = FontFamily.Serif,
        fontSize = 15.sp,
        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
        maxLines = 1
    )
}
