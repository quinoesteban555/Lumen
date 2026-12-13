package dev.odinportal.lumen.core.romm

/** A picked folder in memory: ids are paths ("" the folder itself). */
class MemoryTree : FileTree {
    val files = sortedMapOf<String, ByteArray>()
    val dirs = sortedSetOf("")
    val modified = mutableMapOf<String, Long>()

    override val rootId = ""

    private fun parent(path: String) = path.substringBeforeLast('/', "")
    private fun join(parent: String, name: String) = if (parent.isEmpty()) name else "$parent/$name"

    fun put(path: String, bytes: ByteArray, at: Long = 10) {
        var dir = parent(path)
        while (dir.isNotEmpty()) {
            dirs += dir
            dir = parent(dir)
        }
        files[path] = bytes
        modified[path] = at
    }

    fun remove(path: String) {
        files.remove(path)
    }

    override fun children(id: String): List<FileTree.Entry> =
        dirs.filter { it.isNotEmpty() && parent(it) == id }.map { FileTree.Entry(it, it.substringAfterLast('/'), true, 0) } +
            files.keys.filter { parent(it) == id }.map { FileTree.Entry(it, it.substringAfterLast('/'), false, modified[it] ?: 10) }

    override fun read(id: String): ByteArray = files.getValue(id)

    override fun write(parentId: String, name: String, bytes: ByteArray) = put(join(parentId, name), bytes)

    override fun folder(parentId: String, name: String): String = join(parentId, name).also { dirs += it }
}
