package ru.hdlabs.treex.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface PersonDao {
    @Query("SELECT * FROM people")
    fun observeAll(): Flow<List<PersonEntity>>

    @Query("SELECT * FROM people")
    suspend fun all(): List<PersonEntity>

    @Query("SELECT * FROM people WHERE id = :id")
    suspend fun get(id: String): PersonEntity?

    // 1.0.63: @Upsert вместо @Insert(REPLACE). REPLACE в SQLite = DELETE + INSERT,
    // а family_children связан FK ON DELETE CASCADE — любой REPLACE стираал ВСЕ связи
    // «родитель–ребёнок» при каждом сохранении карточки (дефект «не добавляются люди/связи»).
    @Upsert
    suspend fun upsert(person: PersonEntity)

    @Upsert
    suspend fun upsertAll(people: List<PersonEntity>)

    @Query("DELETE FROM people WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM people")
    suspend fun deleteAll()
}
