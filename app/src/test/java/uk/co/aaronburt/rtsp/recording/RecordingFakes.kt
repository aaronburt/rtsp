package uk.co.aaronburt.rtsp.recording

import android.net.Uri
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

/** Runs everything on the calling thread so tests see each step at once. */
class DirectExecutor : AbstractExecutorService() {
    private var shutdown = false
    override fun execute(command: Runnable) = command.run()
    override fun shutdown() { shutdown = true }
    override fun shutdownNow(): MutableList<Runnable> = mutableListOf<Runnable>().also { shutdown = true }
    override fun isShutdown() = shutdown
    override fun isTerminated() = shutdown
    override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
}

class FakePending(val name: String) : PendingRecording {
    override fun open(): FileOutputStream = throw IOException("not used")
}

/** An in-memory store. [accessible] false makes it behave like a folder the app has lost access to. */
class FakeFolderStore(private val prefix: String = "") : FolderRecordingStore {
    val saved = mutableListOf<Recording>()
    val discarded = mutableListOf<String>()
    var accessible = true
    var failCreate: Exception? = null
    private var counter = 0

    override fun isAccessible() = accessible

    override fun displayName() = "Folder $prefix"

    override fun list(): List<Recording> = saved.toList()

    override fun uri(id: String): Uri? = saved.firstOrNull { it.id == id }?.let { Uri.parse("content://test/$prefix$id") }

    override fun delete(id: String): Boolean = saved.removeAll { it.id == id }

    override fun create(title: String, startedAtMs: Long): PendingRecording {
        failCreate?.let { throw it }
        if (!accessible) throw FolderAccessLostException()
        return FakePending("$prefix$title-${counter++}")
    }

    override fun commit(pending: PendingRecording) {
        val name = (pending as FakePending).name
        saved += Recording(name, name, modifiedMs = saved.size.toLong(), sizeBytes = 1)
    }

    override fun discard(pending: PendingRecording) {
        discarded += (pending as FakePending).name
    }
}
