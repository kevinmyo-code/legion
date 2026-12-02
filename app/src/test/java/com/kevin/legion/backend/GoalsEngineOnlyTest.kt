package com.kevin.legion.backend

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Sprint 3a (#507): goals sync through the engine homes ([HomesSync], [HomesWriteThrough],
 * [HomesPull]) and nowhere else. The Supabase LastAspects path (a second reader, writer and four
 * always-open live channels) is gone; this fails the build if one comes back under the old names.
 */
class GoalsEngineOnlyTest {
    private val retired = listOf(
        "LastAspectsBackend",
        "SupabaseLastAspectsBackend",
        "LastAspectsRealtime",
        "LastAspectsSync",
        "LastAspectsWriteThrough",
        "LastAspectsOutboxDrain",
        "LastAspectsBackfill",
    )

    @Test
    fun noSupabaseGoalsClassSurvives() {
        for (name in retired) {
            try {
                Class.forName("com.kevin.legion.backend.$name")
                fail("$name is back: goals sync only through HomesSync")
            } catch (_: ClassNotFoundException) {
                assertTrue(true)
            }
        }
    }
}
