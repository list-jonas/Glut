package dev.listjonas.glut

object BuildInfo {
    const val VERSION = BuildConfig.VERSION_NAME
    /** Authority of the file provider, see the manifest. */
    const val FILES = BuildConfig.APPLICATION_ID + ".files"
}
