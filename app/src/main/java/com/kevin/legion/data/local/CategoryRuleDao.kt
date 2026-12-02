package com.kevin.legion.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update

/** Data Access Object for [CategoryRule]. */
@Dao
interface CategoryRuleDao {
    @Insert
    suspend fun insert(rule: CategoryRule): Long

    /** Every ACTIVE stored rule, oldest first (`deleted = 0` added ledger-config-supabase ticket) -
     * [com.kevin.legion.ledger.LedgerController.applyCategoryRules] applies them in this order so
     * the earliest rule written for a merchant is the one that governs it, per [CategoryRule]'s doc
     * comment. A rule tombstoned by a remote delete must not still fire against future imports. */
    @Query("SELECT * FROM category_rules WHERE deleted = 0 ORDER BY createdAt ASC")
    suspend fun getAll(): List<CategoryRule>

    /** Every row, active AND soft-deleted - [com.kevin.legion.backend.LedgerConfigSync.pull]'s own
     * local match scan, same "getAll(), not getAllActive()" reasoning [MemoryDao.getAll]'s own doc
     * comment gives. */
    @Query("SELECT * FROM category_rules")
    suspend fun getAllIncludingDeleted(): List<CategoryRule>

    /** Every ACTIVE rule for [substring] - [com.kevin.legion.backend.LedgerConfigWriteThrough]'s
     * own lookup before soft-deleting, so each matched row can be tombstoned and pushed
     * individually by its own [CategoryRule.guid] rather than the bare local `DELETE`
     * the old `deleteBySubstring` did. In practice at most one row, per [CategoryRule]'s own doc
     * comment on why a merchant never accumulates two rules, but this returns every match rather
     * than assuming that invariant holds. */
    @Query("SELECT * FROM category_rules WHERE substring = :substring AND deleted = 0")
    suspend fun getActiveBySubstring(substring: String): List<CategoryRule>

    /** Whole-row update - [com.kevin.legion.backend.LedgerConfigSync.pull]'s merge write, and
     * [com.kevin.legion.backend.LedgerConfigWriteThrough]'s local soft-delete. */
    @Update
    suspend fun update(rule: CategoryRule)
}
