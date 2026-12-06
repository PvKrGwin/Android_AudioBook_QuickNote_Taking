package com.praveen.ridernotes.common

private val pcTextNoteMarkerPath = Regex("""recordings/RiderTextNote_[A-Za-z0-9_-]+\.m4a""")
private const val EMPTY_FILE_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

// Legacy Android note discovery uses the audio filename even for a typed note.
internal fun isPcTextNoteMarker(relativePath: String?, sizeBytes: Long?, sha256: String?): Boolean =
    sizeBytes == 0L && sha256 == EMPTY_FILE_SHA256 &&
        relativePath != null && pcTextNoteMarkerPath.matches(relativePath)
