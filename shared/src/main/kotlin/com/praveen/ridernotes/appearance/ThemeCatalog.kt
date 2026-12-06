package com.praveen.ridernotes.appearance

/** Original, stylized scientific and spiritual illustrations, not photographs or portraits. */
enum class ArtMotif {
    NONE, NEBULA, STARS, PLANET, SOLAR, SKY, SPECTRUM, STAR_CORE, DNA, RIBOSOME,
    RADIO, QUANTUM, ATOM, ORBIT, ROCKET, NUMBER, GEOMETRY, BLUEPRINT, GRAVITY,
    WAVE, COIL, RELATIVITY, MANDALA, LOTUS, CONCH, FLUTE, BOW, LION, COSMIC_FORM,
    ELEPHANT, TEMPLE, MANUSCRIPT, MEDITATION, DEVOTIONAL_READING, INDIAN_ARCHITECTURE, CUSTOM
}

data class ArtTheme(
    val id: String, val name: String, val category: String,
    val motif: ArtMotif, val base: Long, val accent: Long, val highlight: Long,
    val detail: String = "", val light: Boolean = false
) {
    val hasArtwork: Boolean get() = motif != ArtMotif.NONE
}

object ThemeCatalog {
    private const val MINIMAL = "Minimal"
    internal const val SPACE = "Space & sky"
    private const val NOBEL = "Indian & Indian-origin Nobel scientists"
    private const val SCIENCE = "Indian science & mathematics"
    private const val WORLD = "Global science & mathematics"
    private const val DIVINE = "Divine & meditation"
    private const val GURUS = "Indian philosophers & gurus"
    private const val TEMPLES = "Indian temple architecture"
    private const val PERSONAL = "Personal artwork"

    private fun t(id: String, name: String, category: String, motif: ArtMotif, base: Long,
                  accent: Long, highlight: Long, detail: String = "") =
        ArtTheme(id, name, category, motif, base, accent, highlight, detail)

    val themes = listOf(
        ArtTheme("light", "Clean light", MINIMAL, ArtMotif.NONE, 0xFFF6F8FAL, 0xFF28536BL, 0xFF5B7C8DL, light = true),
        t("dark", "Clean dark", MINIMAL, ArtMotif.NONE, 0xFF111827L, 0xFF9DC5EDL, 0xFFB7DCEEL),
        t("amoled", "AMOLED black", MINIMAL, ArtMotif.NONE, 0xFF000000L, 0xFFA8C9F0L, 0xFFD4DDFAL),
        t("soft-dark", "Frosted midnight", MINIMAL, ArtMotif.NEBULA, 0xFF101A2CL, 0xFF6D96BCL, 0xFF9EE4DCL, "Quiet midnight"),
        t("galaxy", "Spiral galaxy", SPACE, ArtMotif.NEBULA, 0xFF100D35L, 0xFFA078E8L, 0xFF77DDFAL),
        t("deep-space", "Deep space", SPACE, ArtMotif.STARS, 0xFF061323L, 0xFF75B8FFL, 0xFFD8E6FFL),
        t("stars", "Constellation sky", SPACE, ArtMotif.STARS, 0xFF1B1940L, 0xFFBEAAFFL, 0xFFFFD6A3L),
        t("sky", "Twilight sky", SPACE, ArtMotif.SKY, 0xFF23496BL, 0xFF74CBFFL, 0xFFFFCF93L),
        t("planets", "Planetary rings", SPACE, ArtMotif.PLANET, 0xFF111B39L, 0xFFD0A5E8L, 0xFFFFC7A0L),
        t("sun", "Solar corona", SPACE, ArtMotif.SOLAR, 0xFF31142AL, 0xFFFF944DL, 0xFFFFDF90L),
        t("raman", "C. V. Raman", NOBEL, ArtMotif.SPECTRUM, 0xFF10253BL, 0xFF62D9E7L, 0xFFF4C98BL, "Raman scattering · light & matter"),
        t("chandrasekhar", "Subrahmanyan Chandrasekhar", NOBEL, ArtMotif.STAR_CORE, 0xFF0F1637L, 0xFF90B6FFL, 0xFFF5D99FL, "Stellar structure · white dwarfs"),
        t("khorana", "Har Gobind Khorana", NOBEL, ArtMotif.DNA, 0xFF103433L, 0xFF55D8B9L, 0xFFDBF5A7L, "Genetic code · molecular life"),
        t("ramakrishnan", "Venkatraman Ramakrishnan", NOBEL, ArtMotif.RIBOSOME, 0xFF28213FL, 0xFFB7A2FFL, 0xFF7FDDCFL, "Ribosome · molecular architecture"),
        t("jc-bose", "Jagadish Chandra Bose", SCIENCE, ArtMotif.RADIO, 0xFF142C38L, 0xFF65D5B7L, 0xFFF4D58DL, "Radio waves · plant response"),
        t("sn-bose", "Satyendra Nath Bose", SCIENCE, ArtMotif.QUANTUM, 0xFF171D3FL, 0xFF8AABFFL, 0xFFCAB6FFL, "Quantum statistics"),
        t("bhabha", "Homi J. Bhabha", SCIENCE, ArtMotif.ATOM, 0xFF172D43L, 0xFF77C5FFL, 0xFFFFCB8CL, "Particle physics"),
        t("sarabhai", "Vikram Sarabhai", SCIENCE, ArtMotif.ORBIT, 0xFF133240L, 0xFF69C9E0L, 0xFFF5CF91L, "Space research · orbital paths"),
        t("kalam", "A. P. J. Abdul Kalam", SCIENCE, ArtMotif.ROCKET, 0xFF192B49L, 0xFF8CB9F6L, 0xFFFFBB6DL, "Aeronautics · flight"),
        t("ramanujan", "Srinivasa Ramanujan", SCIENCE, ArtMotif.NUMBER, 0xFF2C1D3FL, 0xFFE0BFFFL, 0xFFF6D6A2L, "1729 · infinite series"),
        t("aryabhata", "Aryabhata", SCIENCE, ArtMotif.ORBIT, 0xFF26233BL, 0xFFE7BD7EL, 0xFFA9D7ECL, "Astronomy · mathematics"),
        t("brahmagupta", "Brahmagupta", SCIENCE, ArtMotif.GEOMETRY, 0xFF29343AL, 0xFFB5D9B3L, 0xFFF7D18BL, "Zero · arithmetic · geometry"),
        t("bhaskara", "Bhaskara II", SCIENCE, ArtMotif.NUMBER, 0xFF34243AL, 0xFFE5AD8FL, 0xFFE7DDACL, "Līlāvatī · mathematics"),
        t("madhava", "Madhava of Sangamagrama", SCIENCE, ArtMotif.WAVE, 0xFF143936L, 0xFF8BD7BDL, 0xFFEBD1A2L, "Infinite series · trigonometry"),
        t("da-vinci", "Leonardo da Vinci", WORLD, ArtMotif.BLUEPRINT, 0xFF342A29L, 0xFFDFB78BL, 0xFFF0E0BBL, "Geometry · invention · observation"),
        t("newton", "Isaac Newton", WORLD, ArtMotif.GRAVITY, 0xFF18283AL, 0xFF9ABEEBL, 0xFFF6CF8FL, "Motion · gravitation · optics"),
        t("schrodinger", "Erwin Schrödinger", WORLD, ArtMotif.WAVE, 0xFF21193DL, 0xFFAD98F4L, 0xFF79DCE8L, "Quantum wave mechanics"),
        t("bohr", "Niels Bohr", WORLD, ArtMotif.ATOM, 0xFF122C40L, 0xFF83C7FFL, 0xFFFFD49DL, "Atomic structure"),
        t("einstein", "Albert Einstein", WORLD, ArtMotif.RELATIVITY, 0xFF15213DL, 0xFF93B8FFL, 0xFFF0BDDDL, "Space-time · relativity"),
        t("tesla", "Nikola Tesla", WORLD, ArtMotif.COIL, 0xFF171D3EL, 0xFF91BDFFL, 0xFFBE99FFL, "Wardenclyffe Tower · lightning · alternating current"),
        t("noether", "Emmy Noether", WORLD, ArtMotif.GEOMETRY, 0xFF222A42L, 0xFFD0B1FFL, 0xFF91DFD4L, "Symmetry · conservation"),
        t("euler", "Leonhard Euler", WORLD, ArtMotif.NUMBER, 0xFF2B293BL, 0xFFEBD09CL, 0xFF92CFE6L, "Euler’s identity · analysis"),
        t("gauss", "Carl Friedrich Gauss", WORLD, ArtMotif.WAVE, 0xFF1B3342L, 0xFF99DDD0L, 0xFFF4D3A3L, "Number theory · geometry"),
        t("vishnu", "Vishnu · cosmic ocean", DIVINE, ArtMotif.CONCH, 0xFF112B49L, 0xFF80C8EEL, 0xFFFFDA92L, "Lotus · chakra · conch"),
        t("vishwaroopam", "Vishwaroopam · cosmic form", DIVINE, ArtMotif.COSMIC_FORM, 0xFF2C153FL, 0xFFF6AD7FL, 0xFFF9E09FL, "The universal form"),
        t("ganesha", "Ganesha · lotus dawn", DIVINE, ArtMotif.ELEPHANT, 0xFF372139L, 0xFFFFB38CL, 0xFFFFDE93L, "Wisdom & auspicious beginnings"),
        t("krishna", "Krishna · flute & peacock", DIVINE, ArtMotif.FLUTE, 0xFF12313DL, 0xFF65D5B7L, 0xFFFFDA9DL, "Flute · peacock feather"),
        t("rama", "Rama · forest & bow", DIVINE, ArtMotif.BOW, 0xFF15372FL, 0xFF8ED3A5L, 0xFFEAC88AL, "Dharma · bow"),
        t("narasimha", "Narasimha · golden protection", DIVINE, ArtMotif.LION, 0xFF3B2028L, 0xFFFFA457L, 0xFFFFE1A3L, "Courage · protection"),
        t("meditation", "Meditation · quiet lotus", DIVINE, ArtMotif.MEDITATION, 0xFF172B3DL, 0xFF97CEC5L, 0xFFE4CF9AL, "Quiet contemplation"),
        t("krishna-reading", "Little Krishna · reading by the lotus pond", DIVINE, ArtMotif.DEVOTIONAL_READING, 0xFF102E40L, 0xFF69C7C4L, 0xFFFFDA92L, "Peacock feather · open scripture · gentle moonlight"),
        t("saraswati-reading", "Saraswathi · veena & sacred knowledge", DIVINE, ArtMotif.DEVOTIONAL_READING, 0xFF302A42L, 0xFFC1B6F3L, 0xFFFFE6B7L, "Lotus · veena · manuscript"),
        t("ganesha-reading", "Little Ganapathi · the scholar", DIVINE, ArtMotif.DEVOTIONAL_READING, 0xFF392537L, 0xFFFFB993L, 0xFFFFDB93L, "A cheerful seated Ganesha with an open book"),
        t("vishnu-elegant", "Vishnu · serene cosmic wisdom", DIVINE, ArtMotif.DEVOTIONAL_READING, 0xFF142C49L, 0xFF83C8F6L, 0xFFFFDE97L, "Lotus throne · conch · chakra · scripture"),
        t("vishwaroopa-elegant", "Vishwaroopa · radiant universal form", DIVINE, ArtMotif.DEVOTIONAL_READING, 0xFF321A48L, 0xFFBB94F1L, 0xFFFFD394L, "Majestic many-formed artistic interpretation"),
        t("rama-reading", "Rama · forest manuscript", DIVINE, ArtMotif.DEVOTIONAL_READING, 0xFF17392FL, 0xFF8FD2B1L, 0xFFF9D691L, "Peaceful reading pose · bow · woodland"),
        t("shankara", "Adi Shankaracharya", GURUS, ArtMotif.MANUSCRIPT, 0xFF342B38L, 0xFFF0BD83L, 0xFFE9DBB8L, "Advaita · knowledge"),
        t("ramanuja", "Ramanujacharya", GURUS, ArtMotif.TEMPLE, 0xFF25334BL, 0xFFDDB9A2L, 0xFFFFD991L, "Viśiṣṭādvaita · devotion"),
        t("madhva", "Madhvacharya", GURUS, ArtMotif.TEMPLE, 0xFF1C3944L, 0xFF87C7DBL, 0xFFF4CF91L, "Dvaita · devotion"),
        t("vyasa", "Veda Vyasa", GURUS, ArtMotif.MANUSCRIPT, 0xFF35283BL, 0xFFE1B88DL, 0xFFF6E0ACL, "Manuscript · wisdom"),
        t("temple-hoysala", "Hoysala · carved soapstone sanctuary", TEMPLES, ArtMotif.INDIAN_ARCHITECTURE, 0xFF26353CL, 0xFF8DAFB3L, 0xFFF0D19DL, "Star-shaped platform · layered sculptural friezes"),
        t("temple-dravida", "Dravidian · towering vimana", TEMPLES, ArtMotif.INDIAN_ARCHITECTURE, 0xFF382922L, 0xFFCDA775L, 0xFFFFDE9AL, "Stepped sanctuary tower · sculpted tiers"),
        t("temple-gopuram", "Tamil gopuram · twilight gateway", TEMPLES, ArtMotif.INDIAN_ARCHITECTURE, 0xFF203040L, 0xFF85BAC5L, 0xFFFFCB93L, "Multi-tier gateway · intricate miniature niches"),
        t("temple-nagara", "Nagara · soaring shikhara", TEMPLES, ArtMotif.INDIAN_ARCHITECTURE, 0xFF362C38L, 0xFFC5A3D2L, 0xFFF0D09CL, "Curving spire · amalaka crown"),
        t("temple-mandapa", "Mandapa · carved pillars", TEMPLES, ArtMotif.INDIAN_ARCHITECTURE, 0xFF262F38L, 0xFFA0B6BBL, 0xFFE9C489L, "Symmetric colonnade · sculpted ceilings"),
        t("temple-lamps", "Temple corridor · deepa lamps", TEMPLES, ArtMotif.INDIAN_ARCHITECTURE, 0xFF30251FL, 0xFFC3A07CL, 0xFFFFBC61L, "Quiet lamplit stone passage"),
        t("temple-sanctum", "Sanctum · golden dawn", TEMPLES, ArtMotif.INDIAN_ARCHITECTURE, 0xFF362C36L, 0xFFD9B49CL, 0xFFFFE0A1L, "Carved doorway · morning light · lotus relief"),
        t("custom", "My painting / artwork", PERSONAL, ArtMotif.CUSTOM, 0xFF142334L, 0xFFABD4E9L, 0xFFF4D4A2L, "Choose an image from this device")
    )

    val categories: List<String> get() = themes.map { it.category }.distinct()
    fun find(id: String): ArtTheme = themes.firstOrNull { it.id == id } ?: themes.first { it.id == "soft-dark" }

    /** At maximum artwork strength, white pixels are still covered by at least 64% black. */
    fun scrimAlpha(strength: Float): Float {
        // More artwork is visible at ordinary slider settings, but the original
        // maximum-white contrast floor and both endpoints stay unchanged.
        val normalized = strength.takeIf { it.isFinite() }?.coerceIn(0f,1f) ?: .60f
        return .94f - .30f * kotlin.math.sqrt(normalized)
    }
}
