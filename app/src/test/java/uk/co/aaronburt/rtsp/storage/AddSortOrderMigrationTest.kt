package uk.co.aaronburt.rtsp.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AddSortOrderMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "sort-order-migration.db"
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmCredentialCipher { key }
    private var database: CameraDatabase? = null

    @Before
    fun clean() {
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        database?.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun existingCamerasKeepTheOrderTheyWereShownIn() {
        createVersion3Database(
            // id, name, createdAt: shown oldest first, then by name ignoring case.
            listOf("late" to ("Late" to 30L), "b" to ("beta" to 10L), "a" to ("Alpha" to 10L), "mid" to ("Mid" to 20L)),
        )

        val opened = CameraDatabase.open(context, dbName, cipher).also { database = it }
        val rows = runBlocking { opened.cameraDao().all() }
        assertEquals(listOf("a", "b", "mid", "late"), rows.sortedBy { it.sortOrder }.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), rows.map { it.sortOrder }.sorted())
        // The encrypted URLs are untouched.
        val alpha = rows.single { it.id == "a" }
        assertNull(alpha.remoteUrlCipher)
        assertNull(alpha.remoteSubUrlCipher)
        assertFalse(alpha.useRemote)
        assertEquals("rtsp://10.0.0.1/a", cipher.decrypt(alpha.mainUrlCipher, mainUrlContext("a")))
    }

    private fun createVersion3Database(cameras: List<Pair<String, Pair<String, Long>>>) {
        val legacy = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null)
        legacy.execSQL(
            "CREATE TABLE IF NOT EXISTS `cameras` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`mainUrl` TEXT NOT NULL, `subUrl` TEXT, `username` TEXT NOT NULL, `passwordCipher` TEXT, " +
                "`transport` TEXT NOT NULL, `latencyMs` INTEGER NOT NULL, `autoReconnect` INTEGER NOT NULL, " +
                "`startMuted` INTEGER NOT NULL, `favourite` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "`recorderType` TEXT NOT NULL DEFAULT 'Auto', `recorderChannel` INTEGER, `recorderPort` INTEGER, " +
                "PRIMARY KEY(`id`))",
        )
        legacy.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        legacy.execSQL(
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '3611ce285a2fca969f6db50ed004acdb')",
        )
        cameras.forEach { (id, nameAndCreated) ->
            val (name, createdAt) = nameAndCreated
            legacy.execSQL(
                "INSERT INTO cameras (id, name, mainUrl, subUrl, username, passwordCipher, transport, latencyMs, " +
                    "autoReconnect, startMuted, favourite, createdAt) VALUES (?, ?, ?, NULL, '', NULL, 'Tcp', 200, 1, 1, 0, ?)",
                arrayOf(id, name, cipher.encrypt("rtsp://10.0.0.1/$id", mainUrlContext(id)), createdAt),
            )
        }
        legacy.version = 3
        legacy.close()
    }
}
