package com.maha.videodownloader.download

import com.maha.videodownloader.model.ActiveDownloadTask
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object DownloadRepository {
    private val _tasks = MutableStateFlow<List<ActiveDownloadTask>>(emptyList())
    val tasks: StateFlow<List<ActiveDownloadTask>> = _tasks.asStateFlow()

    fun upsert(task: ActiveDownloadTask) {
        _tasks.update { list ->
            val idx = list.indexOfFirst { it.id == task.id }
            if (idx >= 0) {
                list.toMutableList().apply { this[idx] = task }
            } else {
                listOf(task) + list
            }
        }
    }

    fun update(id: String, transform: (ActiveDownloadTask) -> ActiveDownloadTask) {
        _tasks.update { list ->
            list.map { if (it.id == id) transform(it) else it }
        }
    }

    fun remove(id: String) {
        _tasks.update { list -> list.filterNot { it.id == id } }
    }

    fun get(id: String): ActiveDownloadTask? = _tasks.value.firstOrNull { it.id == id }
}
