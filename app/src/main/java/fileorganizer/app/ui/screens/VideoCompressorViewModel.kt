package fileorganizer.app.ui.screens

import android.app.Application
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.abedelazizshe.lightcompressorlibrary.CompressionListener
import com.abedelazizshe.lightcompressorlibrary.VideoCompressor
import com.abedelazizshe.lightcompressorlibrary.VideoQuality
import com.abedelazizshe.lightcompressorlibrary.config.Configuration
import com.abedelazizshe.lightcompressorlibrary.config.SaveLocation
import com.abedelazizshe.lightcompressorlibrary.config.SharedStorageConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

enum class CompressQuality {
    VERY_HIGH, HIGH, MEDIUM, LOW
}

class VideoCompressorViewModel(application: Application) : AndroidViewModel(application) {

    private val _selectedUri = MutableStateFlow<Uri?>(null)
    val selectedUri: StateFlow<Uri?> = _selectedUri.asStateFlow()

    private val _isCompressing = MutableStateFlow(false)
    val isCompressing: StateFlow<Boolean> = _isCompressing.asStateFlow()

    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress.asStateFlow()

    internal val result = OperationResultState()

    // Callbacks and verification can finish after cancellation or after a retry.
    private class CompressionRun(val cancelMessage: String) {
        var encoding = false
    }

    private var activeRun: CompressionRun? = null

    private suspend fun finish(run: CompressionRun, outcome: OperationResult) {
        if (activeRun !== run) return
        activeRun = null
        result.publish(outcome)
        _isCompressing.value = false
        _progress.value = if (outcome.succeeded) 100f else 0f
    }

    fun selectVideo(uri: Uri?) {
        _selectedUri.value = uri
        result.clear()
        _progress.value = 0f
    }

    fun startCompression(
        context: Context,
        quality: CompressQuality,
        successMsg: String,
        failMsg: String,
        cancelMsg: String,
        notSmallerMsg: String,
        qualityProtectedMsg: String
    ) {
        if (_isCompressing.value) return
        val uri = selectedUri.value ?: return

        val run = CompressionRun(cancelMsg)
        activeRun = run
        _isCompressing.value = true
        _progress.value = 0f
        result.clear()

        // Used only when the source bitrate cannot be read. These fallbacks are
        // deliberately gentler than the previous HIGH/MEDIUM mappings.
        val fallbackQuality = when(quality) {
            CompressQuality.VERY_HIGH -> VideoQuality.VERY_HIGH
            CompressQuality.HIGH -> VideoQuality.VERY_HIGH
            CompressQuality.MEDIUM -> VideoQuality.HIGH
            CompressQuality.LOW -> VideoQuality.MEDIUM
        }

        viewModelScope.launch {
            // Query metadata only; do not read the entire source video just to get
            // its size or bitrate, so this does not add a meaningful delay.
            val originalSize = withContext(Dispatchers.IO) {
                getUriSize(context, uri)
            }
            val sourceBitrateBps = withContext(Dispatchers.IO) {
                getVideoBitrateBps(context, uri)
            }

            if (activeRun !== run) return@launch

            // LightCompressor itself uses 2 Mbps as its minimum bitrate threshold.
            // Avoid recompressing an already low-bitrate source because that is where
            // visible blocking/smearing is most likely to appear.
            if (sourceBitrateBps in 1L..2_000_000L) {
                finish(run, OperationResult(qualityProtectedMsg))
                return@launch
            }

            val targetBitrateMbps = if (sourceBitrateBps > 0L) {
                val ratio = when(quality) {
                    CompressQuality.VERY_HIGH -> 0.90
                    CompressQuality.HIGH -> 0.80
                    CompressQuality.MEDIUM -> 0.60
                    CompressQuality.LOW -> 0.45
                }
                val sourceMbps = sourceBitrateBps.toDouble() / 1_000_000.0
                maxOf(2, (sourceMbps * ratio).roundToInt())
            } else {
                null
            }

            run.encoding = true
            VideoCompressor.start(
                context = context,
                uris = listOf(uri),
                isStreamable = false,
                storageConfiguration = SharedStorageConfiguration(
                    saveAt = SaveLocation.movies,
                    subFolderName = "FileKit"
                ),
                configureWith = Configuration(
                    quality = fallbackQuality,
                    videoNames = listOf("FileKit_compressed_${System.currentTimeMillis()}.mp4"),
                    isMinBitrateCheckEnabled = true,
                    videoBitrateInMbps = targetBitrateMbps,
                    disableAudio = false,
                    keepOriginalResolution = true
                ),
                listener = object : CompressionListener {
                    override fun onProgress(index: Int, percent: Float) {
                        viewModelScope.launch {
                            if (activeRun === run) _progress.value = percent
                        }
                    }

                    override fun onStart(index: Int) = Unit

                    override fun onSuccess(index: Int, size: Long, path: String?) {
                        viewModelScope.launch verify@{
                            if (activeRun !== run) return@verify
                            run.encoding = false
                            val outputIsValid = verifyCompressedOutputWithRetry(context, path, size)
                            if (activeRun !== run) return@verify

                            if (!outputIsValid) {
                                deleteInvalidOutput(context, path)
                                val reason = "Compressed video could not be verified after saving"
                                finish(run, OperationResult(failMsg.replace("%1\$s", reason)))
                                return@verify
                            }

                            val outputSize = withContext(Dispatchers.IO) {
                                getCompressedOutputSize(context, path, size)
                            }

                            if (activeRun !== run) return@verify

                            // A valid output is not a useful compression result when
                            // it is the same size or larger than the source. Remove the
                            // extra copy instead of reporting a misleading success.
                            if (originalSize > 0L && outputSize > 0L && outputSize >= originalSize) {
                                deleteInvalidOutput(context, path)
                                finish(run, OperationResult(notSmallerMsg))
                                return@verify
                            }

                            finish(run, OperationResult(successMsg, succeeded = true))
                        }
                    }

                    override fun onFailure(index: Int, failureMessage: String) {
                        viewModelScope.launch {
                            finish(run, OperationResult(failMsg.replace("%1\$s", failureMessage)))
                        }
                    }

                    override fun onCancelled(index: Int) {
                        viewModelScope.launch { finish(run, OperationResult(cancelMsg)) }
                    }
                }
            )
        }
    }

    private fun getVideoBitrateBps(context: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                ?.toLongOrNull() ?: -1L
        } catch (e: Exception) {
            e.printStackTrace()
            -1L
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private suspend fun verifyCompressedOutputWithRetry(
        context: Context,
        path: String?,
        reportedSize: Long
    ): Boolean = withContext(Dispatchers.IO) {
        if (verifyCompressedOutput(context, path, reportedSize)) {
            return@withContext true
        }

        // Only wait when the first verification fails. Normal successful
        // compressions have no added delay.
        delay(100)
        verifyCompressedOutput(context, path, reportedSize)
    }

    private fun verifyCompressedOutput(context: Context, path: String?, reportedSize: Long): Boolean {
        if (path.isNullOrBlank() || reportedSize <= 0L) return false

        val outputUri = pathToUri(path)

        val hasSavedData = try {
            if (outputUri.scheme == "content") {
                context.contentResolver.openInputStream(outputUri)?.use { input ->
                    input.read() != -1
                } == true
            } else {
                val filePath = outputUri.path ?: path
                val file = File(filePath)
                file.exists() && file.isFile && file.length() > 0L
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }

        if (!hasSavedData) return false

        val retriever = MediaMetadataRetriever()
        return try {
            if (outputUri.scheme == "content") {
                retriever.setDataSource(context, outputUri)
            } else {
                val filePath = outputUri.path ?: path
                retriever.setDataSource(filePath)
            }

            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0

            duration > 0L && width > 0 && height > 0
        } catch (e: Exception) {
            e.printStackTrace()
            false
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun getCompressedOutputSize(context: Context, path: String?, reportedSize: Long): Long {
        if (path.isNullOrBlank()) return reportedSize

        val outputUri = pathToUri(path)
        val actualSize = if (outputUri.scheme == "content") {
            getUriSize(context, outputUri)
        } else {
            val filePath = outputUri.path ?: path
            File(filePath).takeIf { it.exists() && it.isFile }?.length() ?: -1L
        }

        return if (actualSize > 0L) actualSize else reportedSize
    }

    private fun getUriSize(context: Context, uri: Uri): Long {
        if (uri.scheme == "file") {
            return uri.path?.let { File(it).takeIf(File::exists)?.length() } ?: -1L
        }

        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeColumn >= 0 && cursor.moveToFirst() && !cursor.isNull(sizeColumn)) {
                    val size = cursor.getLong(sizeColumn)
                    if (size > 0L) return size
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                if (descriptor.length > 0L) return descriptor.length
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                if (descriptor.statSize > 0L) return descriptor.statSize
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return -1L
    }

    private fun deleteInvalidOutput(context: Context, path: String?) {
        if (path.isNullOrBlank()) return

        val outputUri = pathToUri(path)
        try {
            if (outputUri.scheme == "content") {
                context.contentResolver.delete(outputUri, null, null)
            } else {
                val filePath = outputUri.path ?: path
                File(filePath).takeIf { it.exists() }?.delete()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun pathToUri(path: String): Uri {
        return when {
            path.startsWith("content://", ignoreCase = true) -> Uri.parse(path)
            path.startsWith("file://", ignoreCase = true) -> Uri.parse(path)
            else -> Uri.fromFile(File(path))
        }
    }

    fun cancelCompression() {
        val run = activeRun ?: return
        viewModelScope.launch { finish(run, OperationResult(run.cancelMessage)) }
        if (run.encoding) VideoCompressor.cancel()
    }
}
