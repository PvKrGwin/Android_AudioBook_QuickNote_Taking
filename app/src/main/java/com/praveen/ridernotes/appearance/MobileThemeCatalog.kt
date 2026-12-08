package com.praveen.ridernotes.appearance

internal object MobileThemeCatalog {
    private const val CELL = "Cell biology"
    private const val BIOLOGY = "Human biology"
    private const val COMPUTING = "AI & computing"
    private const val CONSCIOUSNESS = "Mind & consciousness"
    private const val ADAS = "Automotive & ADAS"
    private const val ABSTRACT = "Abstract"
    private const val SCIENCE = "Indian science & mathematics"
    private const val WORLD = "Global science & mathematics"
    private const val DIVINE = "Divine & meditation"
    private const val SCRIPTURE = "Bhagavad Gita, Vedas & Upanishads"
    private const val GURUS = "Indian philosophers & gurus"
    private const val MUSIC = "Carnatic music & bhakti"

    private fun scene(
        id: String, name: String, category: String, motif: ArtMotif,
        base: Long, accent: Long, highlight: Long, detail: String = ""
    ) = ArtTheme(id, name, category, motif, base, accent, highlight, detail)

    private val mobileThemes = listOf(
        scene("m17-black-hole-accretion", "Black hole · Accretion disk", ThemeCatalog.SPACE,
            ArtMotif.GRAVITY, 0xFF211520L, 0xFFFFAB61L, 0xFFFFDAA2L),
        scene("m17-black-hole-lensing", "Black hole · Gravitational lensing", ThemeCatalog.SPACE,
            ArtMotif.GRAVITY, 0xFF171B39L, 0xFFADACF6L, 0xFFAFE4FFL),
        scene("m17-time-dilation", "Time dilation · Relativity", ThemeCatalog.SPACE,
            ArtMotif.RELATIVITY, 0xFF162438L, 0xFF92C8F6L, 0xFFEACD9EL, "An illustration of clocks and motion"),
        scene("m17-animal-cell", "Animal cell · Organelles", CELL,
            ArtMotif.DNA, 0xFF12292FL, 0xFF74D2C5L, 0xFFD8BCEBL, "Nucleus, membrane and organelles"),
        scene("m17-mitochondria", "Animal cell · Mitochondria", CELL,
            ArtMotif.RIBOSOME, 0xFF301C2DL, 0xFFF1A188L, 0xFFFFD1A8L, "A close-up of membrane folds"),
        scene("m17-human-brain", "Human brain", BIOLOGY,
            ArtMotif.BLUEPRINT, 0xFF252032L, 0xFFE9A68AL, 0xFFF3CCE4L, "An anatomical illustration"),
        scene("m17-inside-brain", "Inside the brain", BIOLOGY,
            ArtMotif.BLUEPRINT, 0xFF20182BL, 0xFFE6A88AL, 0xFFFFCFADL, "A midline cutaway"),
        scene("m17-neural-pathways", "Neurons · Branching pathways", BIOLOGY,
            ArtMotif.WAVE, 0xFF19253CL, 0xFF7ECDEEL, 0xFFB4B5F8L, "Biological neurons and dendrites"),
        scene("m17-human-heart", "Human heart", BIOLOGY,
            ArtMotif.BLUEPRINT, 0xFF321D26L, 0xFFE6A38BL, 0xFFF7CEC0L, "An anatomical illustration"),
        scene("m17-inside-eye", "Inside the eye", BIOLOGY,
            ArtMotif.BLUEPRINT, 0xFF122737L, 0xFF99CCDFL, 0xFFF8C48BL, "Lens · retina · optic nerve"),
        scene("m17-inner-ear", "Inner ear", BIOLOGY,
            ArtMotif.WAVE, 0xFF102A2BL, 0xFF88D5CAL, 0xFFF5BE8CL, "Cochlea · semicircular canals"),
        scene("m17-larynx", "Inside the larynx", BIOLOGY,
            ArtMotif.BLUEPRINT, 0xFF251C34L, 0xFFC2B6F1L, 0xFFF1AAC2L, "Vocal folds · cartilage"),
        scene("m17-inside-lungs", "Inside the lungs", BIOLOGY,
            ArtMotif.BLUEPRINT, 0xFF12262CL, 0xFF81C7C4L, 0xFFEABBA7L, "The branching bronchial tree"),
        scene("m17-inside-kidney", "Inside the kidney", BIOLOGY,
            ArtMotif.BLUEPRINT, 0xFF301E28L, 0xFFD9929AL, 0xFFF2C8A1L, "Cortex · medulla · renal pelvis"),
        scene("m17-digestive-system", "Digestive system", BIOLOGY,
            ArtMotif.BLUEPRINT, 0xFF241D33L, 0xFFC297ACL, 0xFFE4AC75L, "Esophagus · stomach · intestines"),
        scene("m17-artificial-intelligence", "Artificial intelligence", COMPUTING,
            ArtMotif.BLUEPRINT, 0xFF20152EL, 0xFFD5A4FFL, 0xFFF7ABD9L),
        scene("m17-neural-network", "Neural network · Connected layers", COMPUTING,
            ArtMotif.GEOMETRY, 0xFF122433L, 0xFF84E5DCL, 0xFFF4AD8BL),
        scene("m17-machine-learning", "Machine learning · Pattern recognition", COMPUTING,
            ArtMotif.SPECTRUM, 0xFF152928L, 0xFF95D7BCL, 0xFFEBC48CL),
        scene("m17-consciousness-reflection", "Consciousness · Still water", CONSCIOUSNESS,
            ArtMotif.MEDITATION, 0xFF172431L, 0xFF90C7D8L, 0xFFF4D8A7L),
        scene("m17-consciousness-awareness", "Consciousness · Layers of awareness", CONSCIOUSNESS,
            ArtMotif.LOTUS, 0xFF241D38L, 0xFFC9AEF0L, 0xFFA6E4DFL),
        scene("m17-adas-road-perception", "ADAS · Road perception", ADAS,
            ArtMotif.BLUEPRINT, 0xFF152630L, 0xFF8CDBE6L, 0xFFFFC182L, "Camera-inspired lane and object cues"),
        scene("m17-adas-night-drive", "ADAS · Night drive", ADAS,
            ArtMotif.BLUEPRINT, 0xFF17223BL, 0xFF90BBEAL, 0xFFF6BA73L, "Driver-assistance cues at blue hour"),
        scene("m17-abstract-indigo-flow", "Indigo flow", ABSTRACT,
            ArtMotif.WAVE, 0xFF181B3BL, 0xFFB4ABF3L, 0xFF91E0FBL),
        scene("m17-abstract-amber-geometry", "Amber geometry", ABSTRACT,
            ArtMotif.GEOMETRY, 0xFF281F1DL, 0xFFE3AC72L, 0xFFFFD49DL),
        scene("m17-janaki-ammal", "Janaki Ammal", SCIENCE,
            ArtMotif.DNA, 0xFF112B25L, 0xFF83D1B3L, 0xFFE4BC7BL, "Botany · plant cytogenetics"),
        scene("m17-meghnad-saha", "Meghnad Saha", SCIENCE,
            ArtMotif.SPECTRUM, 0xFF191F3DL, 0xFF9AB9FAL, 0xFFF3C286L, "Astrophysics · stellar spectra"),
        scene("m17-nilakantha-somayaji", "Nilakantha Somayaji", SCIENCE,
            ArtMotif.ORBIT, 0xFF231C35L, 0xFF8ED2CCL, 0xFFEBC48CL, "Kerala school · planetary astronomy"),
        scene("m17-marie-curie", "Marie Curie", WORLD,
            ArtMotif.ATOM, 0xFF152838L, 0xFF8ED6CBL, 0xFFEFC18AL, "Radioactivity · laboratory science"),
        scene("m17-katherine-johnson", "Katherine Johnson", WORLD,
            ArtMotif.ORBIT, 0xFF162638L, 0xFFB8D6F1L, 0xFFF6AD86L, "Orbital mechanics · spaceflight"),
        scene("m17-maryam-mirzakhani", "Maryam Mirzakhani", WORLD,
            ArtMotif.GEOMETRY, 0xFF2B1D36L, 0xFF8ED9CBL, 0xFFF5D9A5L, "Geometry · dynamical systems"),
        scene("m17-saraswathi-lotus", "Saraswathi · Lotus and veena", DIVINE,
            ArtMotif.DEVOTIONAL_READING, 0xFF222034L, 0xFFC3AFE7L, 0xFFF4DDA6L),
        scene("m17-gita-chariot", "Bhagavad Gita · Krishna and Arjuna", SCRIPTURE,
            ArtMotif.MANUSCRIPT, 0xFF30231BL, 0xFFD9A36EL, 0xFFF8D9A6L),
        scene("m17-gita-vishvarupa", "Bhagavad Gita · The cosmic vision", SCRIPTURE,
            ArtMotif.COSMIC_FORM, 0xFF1B203DL, 0xFF9DB2F2L, 0xFFF8CE80L),
        scene("m17-vedas-dawn", "Vedas · The oral tradition", SCRIPTURE,
            ArtMotif.MANUSCRIPT, 0xFF202832L, 0xFFDAA264L, 0xFFF4D48BL),
        scene("m17-upanishads-forest", "Upanishads · Forest dialogue", SCRIPTURE,
            ArtMotif.MEDITATION, 0xFF1E2B2CL, 0xFF8ECCB3L, 0xFFF4D5A2L),
        scene("m17-chanakya-arthashastra", "Chanakya · Arthashastra", GURUS,
            ArtMotif.MANUSCRIPT, 0xFF252C20L, 0xFFB4BC79L, 0xFFF0CF90L),
        scene("m17-vivekananda-chicago", "Swami Vivekananda · Chicago", GURUS,
            ArtMotif.MEDITATION, 0xFF321F25L, 0xFFD58B60L, 0xFFF7D2A6L),
        scene("m17-ramakrishna-dakshineswar", "Ramakrishna Paramahamsa · Dakshineswar", GURUS,
            ArtMotif.TEMPLE, 0xFF2B2537L, 0xFFC3A8D4L, 0xFFF7D6A9L),
        scene("m17-purandara-dasa", "Purandara Dasa", MUSIC,
            ArtMotif.DEVOTIONAL_READING, 0xFF32271FL, 0xFFE6A64FL, 0xFFFCE1ACL),
        scene("m17-tyagaraja", "Tyagaraja Swamy", MUSIC,
            ArtMotif.DEVOTIONAL_READING, 0xFF30271FL, 0xFFD8B279L, 0xFFF3D7A6L),
        scene("m17-muthuswami-dikshitar", "Muthuswami Dikshitar", MUSIC,
            ArtMotif.DEVOTIONAL_READING, 0xFF35261FL, 0xFFE2AA63L, 0xFFF8DDA1L),
        scene("m17-syama-sastri", "Syama Sastri", MUSIC,
            ArtMotif.DEVOTIONAL_READING, 0xFF302337L, 0xFFD39AB3L, 0xFFF5CEB9L),
        scene("m17-swathi-thirunal", "Swathi Thirunal", MUSIC,
            ArtMotif.DEVOTIONAL_READING, 0xFF2E2921L, 0xFFD6B76DL, 0xFFF8DDB0L),
        scene("m17-kanaka-dasa", "Kanaka Dasa", MUSIC,
            ArtMotif.DEVOTIONAL_READING, 0xFF322A20L, 0xFFD7A55DL, 0xFFF5DCB0L)
    )
    private val mobileThemeIds = mobileThemes.mapTo(hashSetOf()) { it.id }

    val themes = ThemeCatalog.themes + mobileThemes
    val categories = themes.map { it.category }.distinct()
    private val themesById = themes.associateBy { it.id }

    fun find(id: String): ArtTheme = themesById[id] ?: ThemeCatalog.find(id)

    fun isMobileTheme(id: String): Boolean = id in mobileThemeIds
}
