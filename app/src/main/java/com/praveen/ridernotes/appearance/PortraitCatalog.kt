package com.praveen.ridernotes.appearance

/**
 * Historical photographs or explicitly labelled artistic representations.
 * The bundled PNGs are resized with feathered edges; original credits and licenses remain
 * available here and on each source page. No image is downloaded by the phone.
 */
data class PortraitSource(
    val themeId: String,
    val file: String,
    val creator: String,
    val license: String,
    val licenseUrl: String,
    val kind: String
) {
    val sourceUrl: String get() = "https://commons.wikimedia.org/wiki/File:" +
        java.net.URLEncoder.encode(file.replace(' ', '_'), "UTF-8").replace("+", "%20")
    val asset: String get() = "theme-portraits/$themeId.png"
}

object PortraitCatalog {
    private const val PD = "Public domain"
    private const val PD_URL = "https://creativecommons.org/publicdomain/mark/1.0/"
    private const val CC0 = "CC0 1.0"
    private const val CC0_URL = "https://creativecommons.org/publicdomain/zero/1.0/"
    private const val PHOTO = "Historical photograph"
    private const val PAINTING = "Historical artistic depiction"
    private const val SCULPTURE = "Photograph of a traditional or later sculpture"
    val sources = listOf(
        PortraitSource("tesla", "Tesla Sarony.jpg", "Napoleon Sarony", PD, PD_URL, PHOTO),
        PortraitSource("einstein", "Albert Einstein 1921.jpg", "Harris & Ewing Studio / National Portrait Gallery", CC0, CC0_URL, PHOTO),
        PortraitSource("raman", "C V Raman.jpg", "Unknown photographer; Presidency College centenary volume (1940)", PD, PD_URL, PHOTO),
        PortraitSource("chandrasekhar", "Subrahmanyan Chandrasekhar.jpg", "American Institute of Physics, Emilio Segrè Visual Archives, Gift of Kameshwar Wali", "AIP attribution permission", "https://aip.libguides.com/esva/permissions", PHOTO),
        PortraitSource("khorana", "Har Gobind Khorana.jpg", "US National Institutes of Health; unknown photographer", PD, PD_URL, PHOTO),
        PortraitSource("ramakrishnan", "Venki Ramakrishnan.jpg", "The Royal Society", "CC BY-SA 3.0", "https://creativecommons.org/licenses/by-sa/3.0/", PHOTO),
        PortraitSource("jc-bose", "J. C. Bose (1907).jpg", "Patrick Geddes, The Life and Work of Sir Jagadis C. Bose (1920)", PD, PD_URL, PHOTO),
        PortraitSource("sn-bose", "Satyendra-nath-bose.jpg", "Unknown photographer; Falguni Sarkar / The S.N. Bose Project", PD, PD_URL, PHOTO),
        PortraitSource("bhabha", "Homi Jehangir Bhabha.jpg", "Konrad Jacobs / Oberwolfach Photo Collection", "CC BY-SA 2.0 DE", "https://creativecommons.org/licenses/by-sa/2.0/de/", PHOTO),
        PortraitSource("sarabhai", "Vikram Sarabhai.jpg", "NASA", PD, PD_URL, PHOTO),
        PortraitSource("kalam", "A.P.J Abdul Kalam.jpg", "Pushkarv", "CC BY 3.0", "https://creativecommons.org/licenses/by/3.0/", PHOTO),
        PortraitSource("ramanujan", "Srinivasa Ramanujan- Add. MS a947.jpg", "Unknown photographer; Trinity College Cambridge, Add. MS a.94.7", PD, PD_URL, PHOTO),
        PortraitSource("aryabhata", "Aryabhatta of Bihar.jpg", "Cpjha13", "CC BY-SA 4.0", "https://creativecommons.org/licenses/by-sa/4.0/", SCULPTURE),
        PortraitSource("brahmagupta", "Bas-relief of Brahmagupta.jpg", "Pur 0 0; Shaheedi Park relief, Delhi", CC0, CC0_URL, SCULPTURE),
        PortraitSource("da-vinci", "Francesco Melzi - Portrait of LeonardoFXD2.jpg", "Francesco Melzi; digital preparation Pixel8tor", PD, PD_URL, PAINTING),
        PortraitSource("newton", "GodfreyKneller-IsaacNewton-1689.jpg", "Godfrey Kneller", PD, PD_URL, PAINTING),
        PortraitSource("schrodinger", "Erwin Schrödinger profile.jpg", "Robertson / Smithsonian Institution Libraries, SIL14-S002-11", "No known copyright restrictions", "https://www.flickr.com/commons/usage/", PHOTO),
        PortraitSource("bohr", "Niels Bohr.jpg", "AB Lagrelius & Westphal / Nobel Foundation", PD, PD_URL, PHOTO),
        PortraitSource("noether", "Noether.jpg", "Unknown photographer", PD, PD_URL, PHOTO),
        PortraitSource("euler", "Leonhard Euler.jpg", "Jakob Emanuel Handmann", PD, PD_URL, PAINTING),
        PortraitSource("gauss", "Carl Friedrich Gauss.jpg", "Christian Albrecht Jensen", PD, PD_URL, PAINTING),
        PortraitSource("shankara", "Raja Ravi Varma - Sankaracharya.jpg", "Raja Ravi Varma Press", PD, PD_URL, PAINTING),
        PortraitSource("ramanuja", "Ramanuja.jpg", "Pakideadithya", CC0, CC0_URL, SCULPTURE),
        PortraitSource("madhva", "Shri Madhvacharya Vigraha, Pajaka, Udupi.jpg", "AR767", CC0, CC0_URL, SCULPTURE),
        PortraitSource("vyasa", "The sage Vyasa and the king Janamejaya..jpg", "Paithan style, British Museum collection", PD, PD_URL, PAINTING)
    )
    fun find(id: String): PortraitSource? = sources.firstOrNull { it.themeId == id }
}
