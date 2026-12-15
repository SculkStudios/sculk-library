package studio.sculk.text

import studio.sculk.annotation.SculkInternal

/** The one naming rule for theme styles, placeholder names and placeholder arguments. */
@SculkInternal
public object TagNames {
    /** One or more lower-case letters, digits, `_` or `-`, as a regular expression fragment. */
    internal const val PATTERN: String = "[a-z0-9_-]+"

    /** Returns [name] when it follows the rule; otherwise throws [IllegalArgumentException] describing it as [what]. */
    public fun requireValid(name: String, what: String): String {
        require(isValid(name)) { "$what '$name' must be lower-case letters, digits, '_' or '-'." }
        return name
    }

    // PATTERN as a loop: every render checks the name of each of its values.
    private fun isValid(name: String): Boolean {
        if (name.isEmpty()) return false
        for (char in name) if (char !in 'a'..'z' && char !in '0'..'9' && char != '_' && char != '-') return false
        return true
    }
}
