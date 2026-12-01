package com.kevin.legion.ui.settings

/** What the row shows: his choice, whether the engine could be read, and the latest sentence. */
data class EngineBrainUi(
    val loaded: Boolean = false,
    /** The engine answered, so the switch can be used. */
    val readable: Boolean = false,
    /** His own choice, never the operator's override. */
    val asked: Boolean = false,
    val note: String? = null,
)
