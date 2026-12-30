package app.grabador

import java.io.File

/** An empty piece store: the app's own, in a folder of the build. */
fun emptyPieces() = FilePieces(File("build/tmp/pieces/${newId()}").apply { deleteRecursively() })
