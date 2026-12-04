package com.kevin.legion.ai

import android.content.Context

/**
 * Single source of the assistant's identity clause for system instructions.
 *
 * No longer placeholder. The register comes from the [Persona] the active
 * companion profile names, resolved through [personaFor] - which is [ALFRED]
 * for every key since the phone went to one persona (2026-10-27, ADR 0063).
 *
 * [CompanionProfile.persona] holds the persona key and
 * [CompanionProfile.name] the driver's chosen name for it, which may differ
 * from [Persona.defaultName]: a profile can be Alfred's register wearing
 * another name. The name is injected rather than hardcoded into the register
 * for exactly that reason.
 *
 * Replaces Midnight AI's `CompanionIdentity`, which branched between "Zero
 * rides along" and "the driver's own car speaks". Both are gone; the car is
 * data, not a speaker.
 */
object AssistantIdentity {

    /** Full identity clause for the main conversational system instruction. */
    fun clause(context: Context): String {
        val persona = personaFor(CompanionProfile.persona(context))
        return withOwner(withName(persona.clause, persona, CompanionProfile.name(context)), OwnerName.of(context))
    }

    /**
     * The persona's line about his name ([OwnerName.personaLine]) after [clause]: his name when one is
     * known, else an order to use none (2026-11-20: "if you know it" with nothing given let the model
     * invent one). Pure.
     */
    fun withOwner(clause: String, owner: String?): String = clause + "\n\n" + OwnerName.personaLine(owner)

    /**
     * Speech shape for the active persona ([Persona.delivery]): no markdown,
     * codes digit by digit. No accent since 2026-10-28 (Kevin); that lives in
     * the voice preset.
     *
     * Deliberately NOT folded into [clause]: that is who is speaking, this is
     * how it should sound, and only the conversational (voice) path wants it.
     * [shortClause]'s sub-agent callers are text-only - a one-shot JSON
     * extraction is never heard - so spending tokens on delivery there would buy
     * nothing.
     */
    fun delivery(context: Context): String =
        personaFor(CompanionProfile.persona(context)).delivery

    /** Compressed clause for sub-agent one-shot prompts, where tokens are the budget. */
    fun shortClause(context: Context): String {
        val persona = personaFor(CompanionProfile.persona(context))
        val short = withName(persona.shortClause, persona, CompanionProfile.name(context))
        return short + " " + OwnerName.personaLine(OwnerName.of(context))
    }

    /**
     * One line closing the base instruction (Kevin, 2026-10-27): the persona's [Persona.shortClause]
     * under its current name, restated after the rules. It yields to the crisis rule explicitly,
     * because that rule says to stop performing the character and this line comes after it.
     */
    fun anchor(context: Context): String {
        val persona = personaFor(CompanionProfile.persona(context))
        val name = nameOr(CompanionProfile.name(context), persona)
        return "Unless the crisis rule applies, you remain $name throughout: " +
            withName(persona.shortClause, persona, name)
    }

    /** The name he calls the companion: the profile's, or the persona's own when none is saved. */
    fun name(context: Context): String =
        nameOr(CompanionProfile.name(context), personaFor(CompanionProfile.persona(context)))

    /** [saved] trimmed, or [persona]'s default name when it is blank. */
    internal fun nameOr(saved: String, persona: Persona): String = saved.trim().ifBlank { persona.defaultName }

    /** An in-character first hello for the active persona. */
    fun greeting(context: Context): String {
        val persona = personaFor(CompanionProfile.persona(context))
        val chosen = persona.greetings.randomOrNull() ?: "Hello."
        return withName(chosen, persona, CompanionProfile.name(context))
    }

    /**
     * Substitutes a renamed profile's name into copy written for the persona's
     * default. Only rewrites a standalone occurrence of the default name, so
     * "Alfred" inside an ordinary word is never mangled; if the driver kept
     * the default, this is a no-op.
     */
    private fun withName(text: String, persona: Persona, name: String): String {
        val chosen = name.trim()
        if (chosen.isBlank() || chosen == persona.defaultName) return text
        return text.replace(Regex("\\b${Regex.escape(persona.defaultName)}\\b"), chosen)
    }
}
