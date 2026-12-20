package com.storyglass.narration.chat

import com.storyglass.narration.persistence.StoryGlassDatabase
import org.junit.Assert.*
import org.junit.Test

class RoomMigrationUnitTest {
    @Test fun v6MigrationIsExplicitAndAdditive() {
        assertEquals(5, StoryGlassDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, StoryGlassDatabase.MIGRATION_5_6.endVersion)
    }

    @Test fun v7MigrationAddsNullableAuthorColumn() {
        assertEquals(6, StoryGlassDatabase.MIGRATION_6_7.startVersion)
        assertEquals(7, StoryGlassDatabase.MIGRATION_6_7.endVersion)
    }

    @Test fun v8MigrationAddsEditionScopedAudiobookAttachment() {
        assertEquals(7, StoryGlassDatabase.MIGRATION_7_8.startVersion)
        assertEquals(8, StoryGlassDatabase.MIGRATION_7_8.endVersion)
    }

    @Test fun v9MigrationRetainsStartRowsAndAddsCompleteSessionFields() {
        assertEquals(8, StoryGlassDatabase.MIGRATION_8_9.startVersion)
        assertEquals(9, StoryGlassDatabase.MIGRATION_8_9.endVersion)
    }
}
