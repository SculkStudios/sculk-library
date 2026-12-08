package studio.sculk.itest.leaks

import java.io.File
import java.io.RandomAccessFile
import java.util.Properties

/**
 * Reads an HPROF heap dump and reports the shortest paths from GC roots to the class loader of a
 * named class, so a leak test failure names what holds the plugin instead of only that something
 * does. After each path it blocks the edge where the path first enters the plugin and searches
 * again, so independent leaks each get a path. Weak, soft and phantom referents are not followed.
 *
 * Run by the build after a failed leak run, in its own JVM: `HeapPathsKt <dump> <class> <results>`.
 * The paths are appended to the results file as failures, and printed.
 */
fun main(args: Array<String>) {
    require(args.size == 3) { "usage: <heap dump> <class whose loader leaks> <results.properties>" }
    val paths = HeapGraph.read(File(args[0])).pathsToLoaderOf(args[1].replace('.', '/'), MAX_PATHS)
    val results = File(args[2])
    val properties = Properties().apply { if (results.isFile) results.reader().use(::load) }
    if (paths.isEmpty()) {
        properties.setProperty("heap-path-1", "FAIL: no path from a GC root reaches the loader in the dump")
    }
    paths.forEachIndexed { index, path ->
        println("Path ${index + 1} to the leaked class loader:\n  ${path.replace(" -> ", "\n  -> ")}")
        properties.setProperty("heap-path-${index + 1}", "FAIL: $path")
    }
    results.writer().use { properties.store(it, null) }
}

private const val MAX_PATHS = 6

/** A heap graph held as compact arrays: node ids sorted, file offsets, and out-edges in CSR form. */
internal class HeapGraph private constructor(private val file: File, private val idSize: Int) {
    private val strings = HashMap<Long, String>()
    private val classNames = HashMap<Long, Long>()
    private val classSerials = HashMap<Int, Long>()
    private val classes = HashMap<Long, ClassInfo>()
    private val frames = HashMap<Long, String>()
    private val traces = HashMap<Int, LongArray>()
    private val threadsBySerial = HashMap<Int, Pair<Long, Int>>()

    private var ids = LongArray(1 shl 20)
    private var offsets = LongArray(1 shl 20)
    private var kinds = ByteArray(1 shl 20)
    private var count = 0

    private val roots = ArrayList<Root>()
    private lateinit var edgeStart: IntArray
    private lateinit var edgeTarget: IntArray

    private class ClassInfo(val superId: Long, val loaderId: Long, val fields: List<Pair<Long, Int>>, val statics: List<Pair<Long, Long>>)

    private class Root(val id: Long, val kind: String, val threadSerial: Int, val frame: Int)

    private fun name(classId: Long): String = classNames[classId]?.let(strings::get) ?: "class@${classId.toString(16)}"

    private fun dotted(classId: Long): String = name(classId).replace('/', '.')

    private fun add(id: Long, offset: Long, kind: Byte) {
        if (count == ids.size) {
            ids = ids.copyOf(count * 2)
            offsets = offsets.copyOf(count * 2)
            kinds = kinds.copyOf(count * 2)
        }
        ids[count] = id
        offsets[count] = offset
        kinds[count] = kind
        count++
    }

    private fun index(id: Long): Int {
        var low = 0
        var high = count - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val value = ids[middle]
            when {
                value < id -> low = middle + 1
                value > id -> high = middle - 1
                else -> return middle
            }
        }
        return -1
    }

    private fun scan() {
        Reader(file, idSize).use { reader ->
            reader.seek(headerLength())
            while (!reader.atEnd()) {
                val tag = reader.u1()
                reader.u4()
                val length = reader.u4().toLong() and 0xFFFFFFFFL
                val end = reader.position + length
                when (tag) {
                    0x01 -> strings[reader.id()] = String(reader.bytes((length - idSize).toInt()), Charsets.UTF_8)

                    0x02 -> {
                        val serial = reader.u4()
                        val classId = reader.id()
                        reader.u4()
                        classNames[classId] = reader.id()
                        classSerials[serial] = classId
                    }

                    0x04 -> {
                        val frameId = reader.id()
                        val method = reader.id()
                        reader.id()
                        reader.id()
                        val classSerial = reader.u4()
                        val line = reader.u4()
                        frames[frameId] = "${classSerials[classSerial]?.let(::dotted) ?: "?"}.${strings[method]}:$line"
                    }

                    0x05 -> {
                        val serial = reader.u4()
                        reader.u4()
                        val frameCount = reader.u4()
                        traces[serial] = LongArray(frameCount) { reader.id() }
                    }

                    0x0C, 0x1C -> scanHeap(reader, end)
                }
                reader.seek(end)
            }
        }
        val order = (0 until count).sortedBy { ids[it] }.toIntArray()
        ids = LongArray(count) { ids[order[it]] }
        offsets = LongArray(count) { offsets[order[it]] }
        kinds = ByteArray(count) { kinds[order[it]] }
    }

    private fun scanHeap(reader: Reader, end: Long) {
        while (reader.position < end) {
            val start = reader.position
            when (val sub = reader.u1()) {
                0xFF -> roots += Root(reader.id(), "unknown root", -1, -1)

                0x01 -> {
                    roots += Root(reader.id(), "JNI global", -1, -1)
                    reader.id()
                }

                0x02 -> roots += Root(reader.id(), "JNI local", reader.u4(), reader.u4())

                0x03 -> roots += Root(reader.id(), "Java frame", reader.u4(), reader.u4())

                0x04 -> roots += Root(reader.id(), "native stack", reader.u4(), -1)

                0x05 -> roots += Root(reader.id(), "system class", -1, -1)

                0x06 -> roots += Root(reader.id(), "thread block", reader.u4(), -1)

                0x07 -> roots += Root(reader.id(), "monitor", -1, -1)

                0x08 -> {
                    val id = reader.id()
                    val serial = reader.u4()
                    threadsBySerial[serial] = id to reader.u4()
                    roots += Root(id, "thread", serial, -1)
                }

                0x20 -> {
                    val classId = reader.id()
                    reader.u4()
                    val superId = reader.id()
                    val loaderId = reader.id()
                    // Signers, protection domain and two reserved ids.
                    repeat(4) { reader.id() }
                    reader.u4()
                    repeat(reader.u2()) {
                        reader.u2()
                        reader.skip(size(reader.u1()))
                    }
                    val statics = ArrayList<Pair<Long, Long>>()
                    repeat(reader.u2()) {
                        val nameId = reader.id()
                        val type = reader.u1()
                        if (type == OBJECT) statics += nameId to reader.id() else reader.skip(size(type))
                    }
                    val fields = List(reader.u2()) { reader.id() to reader.u1() }
                    classes[classId] = ClassInfo(superId, loaderId, fields, statics)
                    add(classId, start, KIND_CLASS)
                }

                0x21 -> {
                    val id = reader.id()
                    reader.u4()
                    reader.id()
                    val length = reader.u4()
                    add(id, start, KIND_INSTANCE)
                    reader.skip(length.toLong())
                }

                0x22 -> {
                    val id = reader.id()
                    reader.u4()
                    val length = reader.u4()
                    reader.id()
                    add(id, start, KIND_OBJECTS)
                    reader.skip(length.toLong() * idSize)
                }

                0x23 -> {
                    val id = reader.id()
                    reader.u4()
                    val length = reader.u4()
                    val type = reader.u1()
                    add(id, start, KIND_PRIMITIVES)
                    reader.skip(length.toLong() * size(type))
                }

                else -> error("Unknown heap sub-record 0x${sub.toString(16)} at $start")
            }
        }
    }

    /** Out-edges of the node at [offset], as (target id, label) pairs. */
    private fun references(reader: Reader, offset: Long, kind: Byte, visit: (Long, () -> String) -> Unit) {
        reader.seek(offset + 1)
        when (kind) {
            KIND_CLASS -> {
                val classId = reader.id()
                val info = classes.getValue(classId)
                visit(info.superId) { "superclass" }
                visit(info.loaderId) { "class loader" }
                info.statics.forEach { (nameId, value) -> visit(value) { "static ${strings[nameId]}" } }
            }

            KIND_INSTANCE -> {
                reader.id()
                reader.u4()
                val classId = reader.id()
                reader.u4()
                visit(classId) { "class" }
                var type: Long = classId
                val weak = isWeakReference(classId)
                while (type != 0L) {
                    val info = classes[type] ?: break
                    for ((nameId, fieldType) in info.fields) {
                        if (fieldType == OBJECT) {
                            val value = reader.id()
                            val field = strings[nameId]
                            if (!(weak && type == referenceClass && field == "referent")) visit(value) { field ?: "?" }
                        } else {
                            reader.skip(size(fieldType))
                        }
                    }
                    type = info.superId
                }
            }

            KIND_OBJECTS -> {
                reader.id()
                reader.u4()
                val length = reader.u4()
                val arrayClass = reader.id()
                visit(arrayClass) { "class" }
                for (i in 0 until length) {
                    val value = reader.id()
                    visit(value) { "[$i]" }
                }
            }
        }
    }

    private var referenceClass = 0L
    private val weakTypes = HashMap<Long, Boolean>()

    private fun isWeakReference(classId: Long): Boolean = weakTypes.getOrPut(classId) {
        var type = classId
        while (type != 0L) {
            when (name(type)) {
                "java/lang/ref/WeakReference", "java/lang/ref/SoftReference", "java/lang/ref/PhantomReference" -> return@getOrPut true
            }
            type = classes[type]?.superId ?: 0L
        }
        false
    }

    private fun buildEdges() {
        referenceClass = classNames.entries.firstOrNull { strings[it.value] == "java/lang/ref/Reference" }?.key ?: 0L
        val sources = IntList()
        val targets = IntList()
        Reader(file, idSize).use { reader ->
            for (node in 0 until count) {
                if (kinds[node] == KIND_PRIMITIVES) continue
                references(reader, offsets[node], kinds[node]) { id, _ ->
                    if (id != 0L) {
                        val target = index(id)
                        if (target >= 0) {
                            sources.add(node)
                            targets.add(target)
                        }
                    }
                }
            }
        }
        edgeStart = IntArray(count + 1)
        for (i in 0 until sources.size) edgeStart[sources[i] + 1]++
        for (i in 0 until count) edgeStart[i + 1] += edgeStart[i]
        val fill = edgeStart.copyOf()
        edgeTarget = IntArray(sources.size)
        for (i in 0 until sources.size) edgeTarget[fill[sources[i]]++] = targets[i]
    }

    /** Up to [limit] paths from a root to the loader of the class named [className] (slash-separated). */
    fun pathsToLoaderOf(className: String, limit: Int): List<String> {
        val classId = classNames.entries.firstOrNull { strings[it.value] == className }?.key ?: return listOf("$className is not in the dump")
        val loaderId = classes[classId]?.loaderId ?: return listOf("$className has no class dump")
        val loader = index(loaderId).takeIf { it >= 0 } ?: return listOf("the loader of $className is not in the dump")
        val owned = ownedBy(loaderId)
        val blockedEdges = HashSet<Long>()
        val blockedRoots = HashSet<Int>()
        val found = ArrayList<String>()
        Reader(file, idSize).use { reader ->
            while (found.size < limit) {
                val (path, root) = search(loader, blockedEdges, blockedRoots) ?: break
                found += describe(reader, path, roots[root])
                val entry = path.indexOfFirst(owned::get)
                if (entry <= 0) blockedRoots += sameHolder(roots[root]) else blockedEdges += edgeKey(path[entry - 1], path[entry])
            }
        }
        return found
    }

    /** Nodes that belong to the plugin: its loader, its classes, their instances and arrays of them. */
    private fun ownedBy(loaderId: Long): java.util.BitSet {
        val owned = java.util.BitSet(count)
        val ownedClasses = classes.filterValues { it.loaderId == loaderId }.keys
        index(loaderId).takeIf { it >= 0 }?.let(owned::set)
        Reader(file, idSize).use { reader ->
            for (node in 0 until count) {
                val classId = when (kinds[node]) {
                    KIND_CLASS -> ids[node]

                    KIND_INSTANCE, KIND_OBJECTS -> {
                        reader.seek(offsets[node] + 1)
                        reader.id()
                        reader.u4()
                        if (kinds[node] == KIND_OBJECTS) reader.u4()
                        reader.id()
                    }

                    else -> continue
                }
                if (classId in ownedClasses) owned.set(node)
            }
        }
        return owned
    }

    /** Every root of the same object or the same thread: one live thread is one finding, not one per stack frame. */
    private fun sameHolder(root: Root): List<Int> = roots.indices.filter { index ->
        val other = roots[index]
        other.id == root.id || (root.threadSerial >= 0 && other.threadSerial == root.threadSerial)
    }

    private fun edgeKey(from: Int, to: Int): Long = (from.toLong() shl 32) or (to.toLong() and 0xFFFFFFFFL)

    private fun search(target: Int, blockedEdges: Set<Long>, blockedRoots: Set<Int>): Pair<IntArray, Int>? {
        val parent = IntArray(count) { UNSEEN }
        val queue = IntArray(count)
        var head = 0
        var tail = 0
        roots.forEachIndexed { rootIndex, root ->
            if (rootIndex in blockedRoots) return@forEachIndexed
            val node = index(root.id)
            if (node >= 0 && parent[node] == UNSEEN) {
                parent[node] = -2 - rootIndex
                queue[tail++] = node
            }
        }
        while (head < tail) {
            val node = queue[head++]
            if (node == target) break
            for (edge in edgeStart[node] until edgeStart[node + 1]) {
                val next = edgeTarget[edge]
                if (parent[next] != UNSEEN || edgeKey(node, next) in blockedEdges) continue
                parent[next] = node
                queue[tail++] = next
            }
        }
        if (parent[target] == UNSEEN) return null
        val path = ArrayList<Int>()
        var node = target
        while (node >= 0) {
            path += node
            node = parent[node]
        }
        return path.reversed().toIntArray() to (-2 - node)
    }

    private fun describe(reader: Reader, path: IntArray, root: Root): String = buildString {
        append("root ").append(root.kind)
        threadsBySerial[root.threadSerial]?.let { (thread, trace) ->
            append(" of thread ").append(threadName(reader, thread))
            if (root.frame >= 0) traces[trace]?.getOrNull(root.frame)?.let { append(" in ").append(frames[it]) }
        }
        append(": ").append(node(reader, path[0]))
        for (i in 1 until path.size) {
            var label = "?"
            references(reader, offsets[path[i - 1]], kinds[path[i - 1]]) { id, field -> if (id == ids[path[i]] && label == "?") label = field() }
            append(" -> .").append(label).append(" = ").append(node(reader, path[i]))
        }
    }

    private fun node(reader: Reader, node: Int): String = when (kinds[node]) {
        KIND_CLASS -> "class ${dotted(ids[node])}"

        KIND_OBJECTS -> {
            reader.seek(offsets[node] + 1 + idSize + 4 + 4)
            "${dotted(reader.id())} array"
        }

        else -> {
            reader.seek(offsets[node] + 1 + idSize + 4)
            val type = dotted(reader.id())
            if (type == "java.lang.Thread" || type.endsWith("Thread") || type.endsWith("Worker")) "$type '${threadName(reader, ids[node])}'" else type
        }
    }

    /** The `name` of a thread instance, read through its String and byte array; "?" when the layout is unexpected. */
    private fun threadName(reader: Reader, threadId: Long): String {
        val name = fieldValue(reader, threadId, "name") ?: return "?"
        val bytes = fieldValue(reader, name, "value") ?: return "?"
        val node = index(bytes).takeIf { it >= 0 && kinds[it] == KIND_PRIMITIVES } ?: return "?"
        reader.seek(offsets[node] + 1 + idSize + 4)
        val length = reader.u4()
        val type = reader.u1()
        if (type != BYTE) return "?"
        val raw = reader.bytes(minOf(length, 200))
        val coder = fieldByte(reader, name, "coder")
        return if (coder == 1) String(raw, Charsets.UTF_16LE) else String(raw, Charsets.ISO_8859_1)
    }

    private fun fieldValue(reader: Reader, id: Long, field: String): Long? {
        var value: Long? = null
        walkFields(reader, id) { name, type ->
            if (type == OBJECT) {
                val read = reader.id()
                if (name == field && value == null) value = read
            } else {
                reader.skip(size(type))
            }
        }
        return value?.takeIf { it != 0L }
    }

    private fun fieldByte(reader: Reader, id: Long, field: String): Int? {
        var value: Int? = null
        walkFields(reader, id) { name, type ->
            if (name == field && type == BYTE && value == null) value = reader.u1() else reader.skip(size(type))
        }
        return value
    }

    private fun walkFields(reader: Reader, id: Long, visit: (String?, Int) -> Unit) {
        val node = index(id).takeIf { it >= 0 && kinds[it] == KIND_INSTANCE } ?: return
        reader.seek(offsets[node] + 1 + idSize + 4)
        var type = reader.id()
        reader.u4()
        while (type != 0L) {
            val info = classes[type] ?: return
            for ((nameId, fieldType) in info.fields) visit(strings[nameId], fieldType)
            type = info.superId
        }
    }

    private fun size(type: Int): Long = when (type) {
        OBJECT -> idSize.toLong()
        4, 8 -> 1
        5, 9 -> 2
        6, 10 -> 4
        7, 11 -> 8
        else -> error("Unknown HPROF type $type")
    }

    private fun headerLength(): Long {
        RandomAccessFile(file, "r").use { raw ->
            var length = 0L
            while (raw.read() != 0) length++
            return length + 1 + 4 + 8
        }
    }

    companion object {
        private const val OBJECT = 2
        private const val BYTE = 8
        private const val KIND_CLASS: Byte = 1
        private const val KIND_INSTANCE: Byte = 2
        private const val KIND_OBJECTS: Byte = 3
        private const val KIND_PRIMITIVES: Byte = 4
        private const val UNSEEN = -1

        fun read(file: File): HeapGraph {
            val idSize = RandomAccessFile(file, "r").use { raw ->
                while (raw.read() != 0) {
                    // Skips the version string.
                }
                raw.readInt()
            }
            return HeapGraph(file, idSize).apply {
                scan()
                buildEdges()
            }
        }
    }
}

/** A growable list of ints, so twenty million edges do not become twenty million boxed integers. */
private class IntList {
    private var values = IntArray(1 shl 20)
    var size = 0
        private set

    fun add(value: Int) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
    }

    operator fun get(index: Int): Int = values[index]
}

/** Big-endian reads over a file with a large buffer; seeking within the buffer costs nothing. */
private class Reader(file: File, private val idSize: Int) : AutoCloseable {
    private val raw = RandomAccessFile(file, "r")
    private val length = raw.length()
    private val buffer = ByteArray(1 shl 20)
    private var bufferStart = 0L
    private var bufferLength = 0
    var position = 0L
        private set

    fun atEnd(): Boolean = position >= length

    fun seek(to: Long) {
        position = to
    }

    private fun fill() {
        if (position >= bufferStart && position < bufferStart + bufferLength) return
        raw.seek(position)
        bufferStart = position
        bufferLength = maxOf(raw.read(buffer, 0, buffer.size), 0)
        check(bufferLength > 0) { "Unexpected end of the heap dump at $position" }
    }

    fun u1(): Int {
        fill()
        val value = buffer[(position - bufferStart).toInt()].toInt() and 0xFF
        position++
        return value
    }

    fun u2(): Int = (u1() shl 8) or u1()

    fun u4(): Int = (u2() shl 16) or u2()

    fun id(): Long = if (idSize == 4) u4().toLong() and 0xFFFFFFFFL else (u4().toLong() shl 32) or (u4().toLong() and 0xFFFFFFFFL)

    fun skip(bytes: Long) {
        position += bytes
    }

    fun bytes(count: Int): ByteArray = ByteArray(count) { u1().toByte() }

    override fun close() = raw.close()
}
