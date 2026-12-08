package com.yingjing.pfa.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CapexSnapshotDao {

    @Insert
    suspend fun insert(entity: CapexSnapshotEntity): Long

    @Query("SELECT * FROM capex_snapshots ORDER BY createdAt DESC, id DESC LIMIT 1")
    fun observeLatest(): Flow<List<CapexSnapshotEntity>>

    @Query("SELECT * FROM capex_snapshots ORDER BY createdAt DESC, id DESC LIMIT 1")
    suspend fun latest(): CapexSnapshotEntity?

    @Query("SELECT * FROM capex_snapshots WHERE id = :id")
    suspend fun getById(id: Long): CapexSnapshotEntity?

    @Query("DELETE FROM capex_snapshots WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Query("SELECT * FROM capex_snapshots ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun observeHistory(limit: Int = 30): Flow<List<CapexSnapshotEntity>>
}
