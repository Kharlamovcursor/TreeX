package ru.hdlabs.treex.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface FamilyDao {
    @Query("SELECT * FROM families")
    fun observeAll(): Flow<List<FamilyEntity>>

    @Query("SELECT * FROM families")
    suspend fun all(): List<FamilyEntity>

    @Query("SELECT * FROM families WHERE id = :id")
    suspend fun byId(id: String): FamilyEntity?

    // 1.0.63: @Upsert вместо @Insert(REPLACE) — REPLACE каскадно стирал family_children.
    @Upsert
    suspend fun upsert(family: FamilyEntity)

    @Query("DELETE FROM families WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM families")
    suspend fun deleteAll()
}
