package app.chompass.services.ondevice

import android.app.Application
import java.io.File
import java.io.RandomAccessFile
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ModelCatalogTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        File(app.filesDir, "models").deleteRecursively()
    }

    @Test
    fun downloadUrls_arePinnedToACommit() {
        val pinned = Regex("/resolve/[0-9a-f]{40}/")
        ModelCatalog.entries.forEach { entry ->
            assertTrue(entry.downloadUrl, pinned.containsMatchIn(entry.downloadUrl))
            assertTrue(entry.downloadUrl.endsWith("/${entry.filename}"))
        }
    }

    @Test
    fun currentArtifact_isNeverMarkedIncompatible() {
        ModelCatalog.entries.forEach { assertFalse(it.isIncompatibleFile(it.sizeBytes)) }
    }

    @Test
    fun isDownloaded_rejectsKnownIncompatibleFile() {
        val manager = ModelDownloadManager(app)
        ModelCatalog.entries.forEach { entry ->
            val file = manager.modelFile(entry).apply { parentFile?.mkdirs() }
            // Sparse files: only the length matters, no gigabytes are written.
            RandomAccessFile(file, "rw").use { it.setLength(entry.incompatibleSizes.single()) }
            assertFalse(entry.modelId, manager.isDownloaded(entry))
            RandomAccessFile(file, "rw").use { it.setLength(entry.sizeBytes) }
            assertTrue(entry.modelId, manager.isDownloaded(entry))
            file.delete()
        }
    }
}
