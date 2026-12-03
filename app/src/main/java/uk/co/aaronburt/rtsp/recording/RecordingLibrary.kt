package uk.co.aaronburt.rtsp.recording

import android.content.SharedPreferences
import android.net.Uri
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A folder outside the app that recordings can be saved to. */
interface FolderRecordingStore : RecordingStore {
    fun isAccessible(): Boolean

    fun displayName(): String?
}

/** Where new recordings are saved. */
sealed interface RecordingFolder {
    data object AppStorage : RecordingFolder

    /** A folder the person picked. [accessible] is false once the app has lost access to it. */
    data class Picked(val uri: Uri, val name: String?, val accessible: Boolean) : RecordingFolder
}

/** What Settings needs to show and change the save folder. */
interface RecordingFolderSettings {
    val folder: StateFlow<RecordingFolder>

    /** Checks whether the picked folder is still usable. Reads from storage, so call it off the main thread. */
    fun refreshFolder(): RecordingFolder

    /** Saves new recordings to [tree]. The caller must already hold persistable access to it. */
    fun useFolder(tree: Uri)

    fun useAppStorage()
}

/** Remembers the picked folder across restarts. */
interface RecordingFolderPreference {
    var treeUri: String?
}

class SharedRecordingFolderPreference(private val prefs: SharedPreferences) : RecordingFolderPreference {
    override var treeUri: String?
        get() = prefs.getString(KEY_TREE_URI, null)
        set(value) {
            prefs.edit().apply { if (value == null) remove(KEY_TREE_URI) else putString(KEY_TREE_URI, value) }.apply()
        }

    private companion object {
        const val KEY_TREE_URI = "recording_tree_uri"
    }
}

/**
 * Every recording the app knows about: those in its own storage, plus those in the folder the person picked.
 * New recordings go to the picked folder when there is one, otherwise to app storage.
 */
class RecordingLibrary(
    private val appStorage: RecordingStore,
    private val preference: RecordingFolderPreference,
    private val openFolder: (Uri) -> FolderRecordingStore,
    private val parseUri: (String) -> Uri = Uri::parse,
) : RecordingStore, RecordingFolderSettings {
    private var picked: FolderRecordingStore? = preference.treeUri?.let { openSafely(parseUri(it)) }
    private var pickedUri: Uri? = preference.treeUri?.let(parseUri)

    private val mutableFolder = MutableStateFlow<RecordingFolder>(
        pickedUri?.let { RecordingFolder.Picked(it, name = null, accessible = picked != null) } ?: RecordingFolder.AppStorage,
    )

    override val folder: StateFlow<RecordingFolder> = mutableFolder.asStateFlow()

    @Synchronized
    override fun refreshFolder(): RecordingFolder {
        val uri = pickedUri ?: return RecordingFolder.AppStorage.also { mutableFolder.value = it }
        val store = picked ?: openSafely(uri)?.also { picked = it }
        val accessible = store?.isAccessible() == true
        val name = if (accessible) store?.displayName() else (mutableFolder.value as? RecordingFolder.Picked)?.name
        return RecordingFolder.Picked(uri, name, accessible).also { mutableFolder.value = it }
    }

    @Synchronized
    override fun useFolder(tree: Uri) {
        pickedUri = tree
        picked = openSafely(tree)
        preference.treeUri = tree.toString()
        refreshFolder()
    }

    @Synchronized
    override fun useAppStorage() {
        pickedUri = null
        picked = null
        preference.treeUri = null
        mutableFolder.value = RecordingFolder.AppStorage
    }

    override fun list(): List<Recording> {
        val folderState = refreshFolder()
        val inFolder = if (folderState is RecordingFolder.Picked && folderState.accessible) {
            picked?.list().orEmpty().map { it.copy(id = FOLDER_PREFIX + it.id) }
        } else {
            emptyList()
        }
        val inApp = appStorage.list().map { it.copy(id = APP_PREFIX + it.id) }
        return (inFolder + inApp).sortedByDescending { it.modifiedMs }
    }

    override fun uri(id: String): Uri? = route(id) { store, inner -> store.uri(inner) }

    override fun delete(id: String): Boolean = route(id) { store, inner -> store.delete(inner) } ?: false

    override fun create(title: String, startedAtMs: Long): PendingRecording {
        val target: RecordingStore = synchronized(this) {
            if (pickedUri == null) {
                appStorage
            } else {
                val store = picked
                if (store == null || !store.isAccessible()) {
                    mutableFolder.value = RecordingFolder.Picked(pickedUri!!, (mutableFolder.value as? RecordingFolder.Picked)?.name, false)
                    throw FolderAccessLostException()
                }
                store
            }
        }
        return Routed(target, target.create(title, startedAtMs))
    }

    @Throws(IOException::class)
    override fun commit(pending: PendingRecording) {
        val routed = pending as Routed
        routed.store.commit(routed.inner)
    }

    override fun discard(pending: PendingRecording) {
        val routed = pending as Routed
        routed.store.discard(routed.inner)
    }

    private inline fun <T> route(id: String, block: (RecordingStore, String) -> T): T? = when {
        id.startsWith(APP_PREFIX) -> block(appStorage, id.removePrefix(APP_PREFIX))
        id.startsWith(FOLDER_PREFIX) -> synchronized(this) { picked }?.let { block(it, id.removePrefix(FOLDER_PREFIX)) }
        else -> null
    }

    private fun openSafely(uri: Uri): FolderRecordingStore? = try {
        openFolder(uri)
    } catch (_: Exception) {
        null
    }

    private class Routed(val store: RecordingStore, val inner: PendingRecording) : PendingRecording {
        override fun open() = inner.open()
    }

    private companion object {
        const val APP_PREFIX = "app:"
        const val FOLDER_PREFIX = "folder:"
    }
}
