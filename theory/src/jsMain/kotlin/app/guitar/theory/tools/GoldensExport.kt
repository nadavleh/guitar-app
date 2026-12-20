@file:OptIn(ExperimentalJsExport::class)

package app.guitar.theory.tools

/**
 * The JS library's goldens surface (backend review G3). CI's kotlin-js job loads the
 * compiled library under Node (tools/kmp-goldens-parity.cjs) and diffs every file
 * these return against tools/goldens/ — the same fixtures the JVM writes and the
 * TypeScript port is verified against, so all three engines are pinned to one truth.
 */
private val rendered: Map<String, String> by lazy { Goldens.render() }

/** File names of every golden, in generation order. */
@JsExport
fun goldenNames(): Array<String> = rendered.keys.toTypedArray()

/** The JSON text of golden [name] exactly as the JVM's emitGoldens writes it; null if unknown. */
@JsExport
fun goldenJson(name: String): String? = rendered[name]
