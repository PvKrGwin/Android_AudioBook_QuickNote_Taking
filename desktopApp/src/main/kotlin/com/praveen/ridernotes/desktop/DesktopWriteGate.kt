package com.praveen.ridernotes.desktop

/** Global guard for every PC mutation while a newer Cloud 1 revision is unresolved. */
object DesktopWriteGate {
    @Volatile
    var readOnly: Boolean = false

    fun allow(snapshot: BackupSnapshot): BackupSnapshot? = snapshot.takeIf { !readOnly }
}
