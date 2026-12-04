package uk.co.aaronburt.rtsp.storage

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Adds the camera list order that people set by dragging. Existing cameras keep the order they were
 * shown in before: oldest first, then by name.
 */
internal object AddSortOrderMigration : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cameras ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            """
            UPDATE cameras SET sortOrder = (
                SELECT COUNT(*) FROM cameras AS earlier
                WHERE earlier.createdAt < cameras.createdAt
                    OR (earlier.createdAt = cameras.createdAt AND lower(earlier.name) < lower(cameras.name))
                    OR (earlier.createdAt = cameras.createdAt AND lower(earlier.name) = lower(cameras.name)
                        AND earlier.id < cameras.id)
            )
            """.trimIndent(),
        )
    }
}
