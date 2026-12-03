package uk.co.aaronburt.rtsp.recording

import android.app.Application
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RecordingLibraryTest {
    private val appStorage = FakeFolderStore("app/")
    private val folder = FakeFolderStore("folder/")
    private val preference = object : RecordingFolderPreference {
        override var treeUri: String? = null
    }
    private val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ACCTV")

    private fun library() = RecordingLibrary(appStorage, preference, openFolder = { folder })

    private fun RecordingStore.record(title: String) = commit(create(title, 0L))

    @Test
    fun savesToAppStorageUntilAFolderIsPicked() {
        val library = library()
        assertEquals(RecordingFolder.AppStorage, library.folder.value)
        library.record("Front")
        assertEquals(1, appStorage.saved.size)
        assertTrue(folder.saved.isEmpty())
    }

    @Test
    fun savesToThePickedFolderAndListsBothPlaces() {
        val library = library()
        library.record("Old")
        library.useFolder(tree)
        library.record("New")

        assertEquals(RecordingFolder.Picked(tree, "Folder folder/", accessible = true), library.folder.value)
        val listed = library.list()
        assertEquals(2, listed.size)
        listed.forEach { assertNotNull(library.uri(it.id)) }
        assertTrue(library.delete(listed.first { it.title.startsWith("folder/") }.id))
        assertTrue(folder.saved.isEmpty())
    }

    @Test
    fun thePickedFolderIsRememberedAfterARestart() {
        library().useFolder(tree)
        val reopened = library()
        reopened.record("After restart")
        assertEquals(1, folder.saved.size)
        assertEquals(tree.toString(), preference.treeUri)
    }

    @Test
    fun losingAccessFailsClearlyInsteadOfSavingSomewhereElse() {
        val library = library()
        library.useFolder(tree)
        folder.accessible = false
        try {
            library.create("Porch", 0L)
            fail("Expected the lost folder to be reported")
        } catch (_: FolderAccessLostException) {
        }
        assertFalse((library.folder.value as RecordingFolder.Picked).accessible)
        assertTrue(appStorage.saved.isEmpty())
        // Recordings in app storage are still listed; the unreachable folder is skipped.
        appStorage.record("Kept")
        assertEquals(1, library.list().size)
    }

    @Test
    fun choosingTheFolderAgainRestoresAccess() {
        val library = library()
        library.useFolder(tree)
        folder.accessible = false
        library.refreshFolder()
        folder.accessible = true
        library.useFolder(tree)
        assertTrue((library.folder.value as RecordingFolder.Picked).accessible)
    }

    @Test
    fun goingBackToAppStorageForgetsTheFolder() {
        val library = library()
        library.useFolder(tree)
        library.useAppStorage()
        assertEquals(RecordingFolder.AppStorage, library.folder.value)
        assertNull(preference.treeUri)
        library.record("Back home")
        assertEquals(1, appStorage.saved.size)
    }
}
