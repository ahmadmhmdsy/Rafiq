package app.rafiq.domain

import app.rafiq.core.contracts.Approval

/**
 * The line the server puts where it cut a long tool input (cut_raw_input in db/repos.py). The
 * server relabels any copy of it in the agent's own text, so a match is always a real cut.
 */
private val CUT_LINE = Regex("(?m)^\\[Rafiq cut ([0-9]{1,9}) characters here\\]$")

/** How many characters of this approval's input the server left out, or null when all of it is here. */
fun Approval.hiddenCharacterCount(): Int? =
    rawInput?.let { CUT_LINE.find(it) }?.groupValues?.get(1)?.toInt()
