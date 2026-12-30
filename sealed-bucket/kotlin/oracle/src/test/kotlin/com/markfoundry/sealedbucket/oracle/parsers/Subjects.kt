package com.markfoundry.sealedbucket.oracle.parsers

import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.util.Base64
import java.util.zip.ZipFile
import org.json.JSONObject

/**
 * [KotlinParsers] in [loader], called by reflection so nothing but strings, bytes and numbers crosses: the tests' own loader (the JVM's
 * org.json jar) or [AndroidJson]'s.
 */
class Kotlin(loader: ClassLoader) {
    private val target = loader.loadClass(KotlinParsers::class.java.name).getDeclaredConstructor().newInstance()
    private val methods = target.javaClass.methods.associateBy { it.name }

    fun call(method: String, vararg args: Any): Any = try {
        methods.getValue(method).invoke(target, *args)
    } catch (e: InvocationTargetException) {
        throw e.cause ?: e
    }

    fun answer(cases: List<Case>): List<String> = cases.map { c ->
        val text by lazy { String(c.input, Charsets.UTF_8) }
        when (c.what) {
            "line" -> call("line", text)
            "segment" -> call("segment", c.input)
            "manifest" -> call("manifest", c.input, c.args[0].toInt())
            "link" -> call("link", c.kotlinText ?: text)
            "url" -> call("url", text, c.args[0])
            "range" -> call("range", text, c.args[0].toLong(), c.args[1].toLong(), c.args[2].toLong())
            "starts" -> call("rangeStarts", text, c.args[0].toInt(), c.args[1].toLong())
            "header" -> call("header", c.input, c.args[0].toInt())
            "json" -> call("json", c.input)
            else -> error("no reader ${c.what}")
        } as String
    }

    fun write(spec: String, withHash: Boolean): String = call("write", spec, withHash) as String

    fun writeSegment(seq: Int, specs: List<String>, replaces: List<Int>): ByteArray = call("writeSegment", seq, specs.joinToString("\n"), replaces.joinToString(",")) as ByteArray
}

/**
 * Android's own org.json (the phone's parser, lenient where the JVM jar is not, with other number types) from Android Studio's layoutlib.jar,
 * which carries the platform's real classes (org.json.JSON exists only there). Extracted at run time into [work]; nothing binary is in git.
 */
object AndroidJson {
    private val layoutlib = File(System.getProperty("parsers.layoutlib") ?: "/Applications/Android Studio.app/Contents/plugins/design-tools/lib/layoutlib.jar")

    fun loader(work: File): ClassLoader? {
        if (!layoutlib.isFile) return null
        val dir = File(work, "android-json")
        ZipFile(layoutlib).use { zip ->
            for (e in zip.entries()) {
                if (!e.name.startsWith("org/json/") || !e.name.endsWith(".class")) continue
                val out = File(dir, e.name)
                out.parentFile.mkdirs()
                zip.getInputStream(e).use { i -> out.outputStream().use { i.copyTo(it) } }
            }
        }
        // The tests' class path without the JVM's org.json jar; the platform loader as parent, so only these copies are seen.
        val anchors = listOf(KotlinParsers::class.java, com.markfoundry.sealedbucket.backup.cloud.CloudEntry::class.java, KotlinVersion::class.java)
            .map { File(it.protectionDomain.codeSource.location.toURI()) }
        val path = (System.getProperty("java.class.path").split(File.pathSeparator).map(::File) + anchors)
            .distinct().filterNot { it.name.startsWith("json-") && it.name.endsWith(".jar") }
        return Shared((listOf(dir) + path).map { it.toURI().toURL() }.toTypedArray(), KotlinParsers::class.java.classLoader)
    }

    /**
     * The Rust door (the package's ShareManifest.read and ShareLink.parse check addresses there), its bindings and JNA come from the tests' own loader: one library
     * and one gate in the process, and none of them reads org.json.
     */
    private class Shared(urls: Array<java.net.URL>, private val tests: ClassLoader) : URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
        private val shared = listOf("com.markfoundry.sealedbucket.backup.cloud.rust.", "com.markfoundry.sealedbucket.ffi.", "com.sun.jna.")

        override fun loadClass(name: String, resolve: Boolean): Class<*> = if (shared.any(name::startsWith)) tests.loadClass(name) else super.loadClass(name, resolve)
    }
}

/** The Rust core through the gcb host's `parse` op (rust/host/src/parse.rs): one process for a batch, cases in a file, answers in another. */
class Rust(private val gcb: File, private val work: File) {
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private var n = 0

    fun answer(cases: List<Case>): List<String> {
        if (cases.isEmpty()) return emptyList()
        work.mkdirs()
        val i = n++
        val input = File(work, "parse-in-$i")
        val output = File(work, "parse-out-$i")
        try {
            input.writeText(cases.joinToString("\n") { c -> (listOf(c.rustWhat, b64.encodeToString(c.input)) + c.rustArgs).joinToString("\t") })
            val p = ProcessBuilder(gcb.path).redirectErrorStream(true).start()
            p.outputStream.use { it.write(JSONObject().put("op", "parse").put("in", input.path).put("out", output.path).toString().toByteArray()) }
            val said = p.inputStream.readBytes().toString(Charsets.UTF_8).trim()
            check(p.waitFor() == 0 && JSONObject(said).optInt("cases") == cases.size) { "gcb parse: $said" }
            return output.readText().split('\n')
        } finally {
            input.delete()
            output.delete()
        }
    }
}
