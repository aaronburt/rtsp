package uk.co.aaronburt.rtsp.storage

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object AddRemoteStreamsMigration : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cameras ADD COLUMN remoteUrl TEXT")
        db.execSQL("ALTER TABLE cameras ADD COLUMN remoteSubUrl TEXT")
        db.execSQL("ALTER TABLE cameras ADD COLUMN useRemote INTEGER NOT NULL DEFAULT 0")
    }
}
