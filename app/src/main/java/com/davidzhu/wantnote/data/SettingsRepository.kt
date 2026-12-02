package com.davidzhu.wantnote.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SettingsRepository(private val dao: SettingsDao) {
    private val writeMutex = Mutex()

    fun observe(): Flow<AppSettings> = dao.observe().map { it ?: AppSettings.DEFAULT }

    suspend fun get(): AppSettings = dao.get() ?: AppSettings.DEFAULT

    suspend fun ensureDefault() {
        writeMutex.withLock {
            if (dao.get() == null) {
                dao.upsert(AppSettings.DEFAULT)
            }
        }
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        writeMutex.withLock {
            val current = dao.get() ?: AppSettings.DEFAULT
            dao.upsert(transform(current).copy(id = 1))
        }
    }
}
