package uk.co.aaronburt.rtsp.storage

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Adds the per-camera recorder playback settings (DVR playback, issue #10). */
internal object AddRecorderSettingsMigration : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cameras ADD COLUMN recorderType TEXT NOT NULL DEFAULT 'Auto'")
        db.execSQL("ALTER TABLE cameras ADD COLUMN recorderChannel INTEGER")
        db.execSQL("ALTER TABLE cameras ADD COLUMN recorderPort INTEGER")
    }
}
