package com.praveen.ridernotes.appearance

/** Original generated character scenes, bundled locally with each platform. */
object CharacterScenes {
    val ids: Set<String> = setOf(
        "aryabhata", "bhabha", "bhaskara", "bohr", "brahmagupta",
        "chandrasekhar", "da-vinci", "einstein", "euler", "ganesha",
        "ganesha-reading", "gauss", "jc-bose", "kalam", "khorana",
        "krishna", "krishna-reading", "madhava", "madhva", "meditation",
        "narasimha", "newton", "noether", "rama", "rama-reading",
        "ramakrishnan", "raman", "ramanuja", "ramanujan", "sarabhai",
        "saraswati-reading", "schrodinger", "shankara", "sn-bose", "tesla",
        "vishnu", "vishnu-elegant", "vishwaroopa-elegant", "vishwaroopam", "vyasa"
    )

    fun asset(id: String): String? = id.takeIf { it in ids }?.let { "theme-scenes/$it.jpg" }

    /** Default strength 0.60 produces 20% full-scene darkening. Header has a separate gradient. */
    fun scrimAlpha(strength: Float): Float {
        val s = strength.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: .60f
        return if (s <= .60f) .75f - .55f * (s / .60f)
        else .20f - .10f * ((s - .60f) / .40f)
    }
}
