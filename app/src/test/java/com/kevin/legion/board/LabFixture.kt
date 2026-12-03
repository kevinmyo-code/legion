package com.kevin.legion.board

import java.io.File
import org.json.JSONObject

/**
 * `shared/cards/lab.json`: one made-up Lab card in the engine's wire shape and the words the phone
 * draws for it, read by the engine's tests too (`server/tests/test_lab.py`). Found by walking up
 * from the test's working directory, as [com.kevin.legion.assistant.cards.SharedCardFixtures] is.
 * Needs org.json, so a Robolectric test. A fresh copy per read: tests may mutate it.
 */
internal object LabFixture {

    private fun file(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, "shared/cards/lab.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("shared/cards/lab.json not found above ${System.getProperty("user.dir")}")
    }

    private val root: JSONObject get() = JSONObject(file().readText())

    /** The card, as `GET /api/lab` sends it. */
    val card: JSONObject get() = root.getJSONObject("card")

    /** The words every phone surface draws for [card]. */
    val words: JSONObject get() = root.getJSONObject("words")
}
