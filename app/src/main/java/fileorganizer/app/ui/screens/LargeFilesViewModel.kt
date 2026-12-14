package fileorganizer.app.ui.screens

import android.app.Application
import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fileorganizer.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class LargeFileItem(
    val id: Long,
    val name: String,
    val size: Long,
    val uri: Uri,
    val path: String
)

class LargeFilesViewModel(application: Application) : AndroidViewModel(application) {
    private val _allFiles = MutableStateFlow<List<LargeFileItem>>(emptyList())

    private val _currentPage = MutableStateFlow(0)
    val currentPage: StateFlow<Int> = _currentPage.asStateFlow()

    private val _pagedFiles = MutableStateFlow<List<LargeFileItem>>(emptyList())
    val pagedFiles: StateFlow<List<LargeFileItem>> = _pagedFiles.asStateFlow()

    private val _selectedFileIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedFileIds: StateFlow<Set<Long>> = _selectedFileIds.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _searchFailed = MutableStateFlow(false)
    val searchFailed: StateFlow<Boolean> = _searchFailed.asStateFlow()

    internal val result = OperationResultState()

    val totalPages: Int
        get() = Math.ceil(_allFiles.value.size.toDouble() / pageSize).toInt()

    private val pageSize = 10

    fun loadFiles() {
        if (_isBusy.value) return

        _isBusy.value = true
        _isLoading.value = true
        _searchFailed.value = false

        viewModelScope.launch {
            try {
                val files = try {
                    withContext(Dispatchers.IO) {
                        queryLargeFiles()
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    _searchFailed.value = true
                    emptyList()
                }

                _allFiles.value = files
                _currentPage.value = 0
                updatePagedFiles()
            } finally {
                _isLoading.value = false
                _isBusy.value = false
            }
        }
    }

    private fun queryLargeFiles(): List<LargeFileItem> {
        val fileList = mutableListOf<LargeFileItem>()
        val seenMediaStoreIds = mutableSetOf<Long>()
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATA
        )

        // Looking for files larger than 50MB to match the UI label.
        val selection = "${MediaStore.Files.FileColumns.SIZE} > ?"
        val selectionArgs = arrayOf((50 * 1024 * 1024).toString())
        val sortOrder = "${MediaStore.Files.FileColumns.SIZE} DESC"

        val context = getApplication<Application>().applicationContext

        val urisToQuery = listOf(
            MediaStore.Files.getContentUri("external"),
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        )

        for (collection in urisToQuery) {
            context.contentResolver.query(
                collection,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val dataColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn) ?: "Unknown"
                    val size = cursor.getLong(sizeColumn)
                    val data = cursor.getString(dataColumn) ?: ""
                    val uri = ContentUris.withAppendedId(collection, id)

                    // Files, Images, and Video can expose the same underlying
                    // MediaStore row. De-duplicate by _ID instead of DATA/path,
                    // which may be unavailable on modern Android versions.
                    if (seenMediaStoreIds.add(id)) {
                        fileList.add(LargeFileItem(id, name, size, uri, data))
                    }
                }
            }
        }

        fileList.sortByDescending { it.size }
        return fileList
    }

    fun nextPage() {
        if (_currentPage.value < totalPages - 1) {
            _currentPage.value++
            updatePagedFiles()
        }
    }

    fun previousPage() {
        if (_currentPage.value > 0) {
            _currentPage.value--
            updatePagedFiles()
        }
    }

    private fun updatePagedFiles() {
        val start = _currentPage.value * pageSize
        val end = Math.min(start + pageSize, _allFiles.value.size)
        if (start < _allFiles.value.size) {
            _pagedFiles.value = _allFiles.value.subList(start, end)
        } else {
            _pagedFiles.value = emptyList()
        }
    }

    fun toggleSelection(fileId: Long) {
        val current = _selectedFileIds.value.toMutableSet()
        if (current.contains(fileId)) {
            current.remove(fileId)
        } else {
            current.add(fileId)
        }
        _selectedFileIds.value = current
    }

    fun clearSelection() {
        _selectedFileIds.value = emptySet()
    }

    fun selectAllInCurrentPage() {
        val currentSelected = _selectedFileIds.value.toMutableSet()
        val currentPageFileIds = _pagedFiles.value.map { it.id }

        val allSelected = currentPageFileIds.isNotEmpty() && currentPageFileIds.all { currentSelected.contains(it) }

        if (allSelected) {
            currentPageFileIds.forEach { currentSelected.remove(it) }
        } else {
            currentSelected.addAll(currentPageFileIds)
        }

        _selectedFileIds.value = currentSelected
    }

    private data class DeleteAttemptResult(
        val deleted: Boolean,
        val permissionDenied: Boolean
    )

    fun deleteSelectedFiles(successMsg: String, failMsg: String, permissionFailMsg: String) {
        if (_isBusy.value) return

        val selected = _selectedFileIds.value
        if (selected.isEmpty()) return

        _isBusy.value = true
        result.clear()

        viewModelScope.launch {
            try {
                val filesToDelete = _allFiles.value.filter { it.id in selected }
                var successCount = 0
                var permissionDenied = false

                withContext(Dispatchers.IO) {
                    filesToDelete.forEach { fileItem ->
                        val attempt = deleteFileAndConfirm(fileItem)
                        if (attempt.deleted) successCount++
                        if (attempt.permissionDenied) permissionDenied = true
                    }
                }

                clearSelection()

                when {
                    successCount > 0 && successCount == selected.size ->
                        result.success(successMsg.replace("%1\$d", successCount.toString()))
                    successCount > 0 -> result.failure(
                        getApplication<Application>().getString(
                            R.string.delete_partial_result,
                            successCount,
                            selected.size - successCount
                        )
                    )
                    permissionDenied -> result.failure(permissionFailMsg)
                    else -> result.failure(failMsg)
                }
            } finally {
                _isBusy.value = false
            }

            loadFiles()
        }
    }

    private fun deleteFileAndConfirm(fileItem: LargeFileItem): DeleteAttemptResult {
        val context = getApplication<Application>().applicationContext
        val file = fileItem.path.takeIf { it.isNotBlank() }?.let(::File)
        val existedOnDiskBefore = file?.exists() == true
        var permissionDenied = false

        try {
            context.contentResolver.delete(fileItem.uri, null, null)
        } catch (e: SecurityException) {
            e.printStackTrace()
            permissionDenied = true
        } catch (e: Exception) {
            e.printStackTrace()
        }

        if (file != null && file.exists()) {
            try {
                file.delete()
            } catch (e: SecurityException) {
                e.printStackTrace()
                permissionDenied = true
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        val confirmedDeleted = if (existedOnDiskBefore) {
            file?.exists() == false
        } else {
            isUriUnavailable(fileItem.uri)
        }

        return DeleteAttemptResult(
            deleted = confirmedDeleted,
            permissionDenied = permissionDenied && !confirmedDeleted
        )
    }

    private fun isUriUnavailable(uri: Uri): Boolean {
        val context = getApplication<Application>().applicationContext
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { false } ?: true
        } catch (e: java.io.FileNotFoundException) {
            true
        } catch (e: SecurityException) {
            false
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
}
