package app.guitar.theory.tools

import java.io.File

/** Writes every golden into [args] 0 (default `tools/goldens`), removing stale files. */
fun main(args: Array<String>) {
    val dir = File(args.getOrElse(0) { "tools/goldens" })
    dir.mkdirs()
    val files = Goldens.render()
    dir.listFiles { f -> f.name.endsWith(".json") && f.name !in files }?.forEach { it.delete() }
    for ((name, text) in files) {
        File(dir, name).writeText(text, Charsets.UTF_8)
        println("wrote ${File(dir, name).absolutePath} (${text.toByteArray(Charsets.UTF_8).size / 1024} KB)")
    }
}
