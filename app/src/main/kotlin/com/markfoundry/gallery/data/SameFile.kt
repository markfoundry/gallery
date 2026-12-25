package com.markfoundry.gallery.data

/**
 * The one rule by which the app's own stores (dates set in Photos, albums of the user's own) decide that a MediaStore
 * row is still the file they recorded (review 1225b, P2 6). A row keeps its id across a move, a rename and an edit in
 * place; after MediaStore rebuilds its database (Media Storage "Clear storage"), an id can name another file.
 * - Same id ([byId]): the same file when the size is unchanged (a move, a rename, a unique name on a collision, the
 *   2-byte rotate), or when the name and the folder both are (an edit in place). A renumbered id rarely keeps either.
 * - Another id ([byPrint]): the same file only when folder, name and size all match (a rebuilt MediaStore, a file put
 *   back where it was).
 * A blank recorded folder (album members saved before folders were recorded) is unknown and matches any folder, so
 * those members keep the old name-or-size rule until they are seen again. Folders compare without case, as Android's
 * shared storage does; nothing here allocates.
 */
object SameFile {
    fun byId(name: String, path: String, size: Long, itemName: String, itemPath: String, itemSize: Long): Boolean =
        itemSize == size || (itemName == name && folderMatches(path, itemPath))

    fun byPrint(name: String, path: String, size: Long, itemName: String, itemPath: String, itemSize: Long): Boolean =
        itemSize == size && itemName == name && folderMatches(path, itemPath)

    private fun folderMatches(recorded: String, path: String): Boolean = recorded.isEmpty() || recorded.equals(path, ignoreCase = true)
}
