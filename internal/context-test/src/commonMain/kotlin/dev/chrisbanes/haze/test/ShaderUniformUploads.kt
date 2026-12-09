// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.test

private val comments = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
private val uniformToken = Regex("""\buniform\b""")
private val declaration = Regex(
  """(layout\s*\(\s*color\s*\)\s*)?\buniform\s+(\w+)\s+(\w+)(?:\s*\[\s*(\d+)\s*])?\s*;""",
)
private val floatType = Regex("""(?:half|float|vec)[234]?""")

/** Records the names, types and counts of Kotlin's runtime shader uploads. */
class ShaderUniformUploads {
  private val uploads = mutableMapOf<String, MutableSet<String>>()
  private val uploadCounts = mutableMapOf<String, Int>()
  val counts: Map<String, Int> get() = uploadCounts

  fun record(name: String, type: String) {
    uploads.getOrPut(name) { mutableSetOf() }.add(type)
    uploadCounts[name] = uploadCounts.getOrElse(name) { 0 } + 1
  }

  fun diff(source: String, unusedDeclarations: Set<String> = emptySet()): List<String> {
    val uncommented = source.replace(comments, " ")
    val declared = declaration.findAll(uncommented).associate { match ->
      val (layout, type, name, arraySize) = match.destructured
      val count = arraySize.toIntOrNull() ?: 1
      val width = type.last().digitToIntOrNull() ?: 1
      name to when {
        layout.isNotEmpty() -> "color"
        type == "shader" -> "shader"
        type == "int" -> "int[$count]"
        floatType.matches(type) -> "float[${count * width}]"
        else -> type
      }
    }
    val declarationCount = uniformToken.findAll(uncommented).count()
    if (declared.size != declarationCount) {
      return listOf("Uniform parser read ${declared.size} of $declarationCount declarations")
    }
    val body = if (unusedDeclarations.isNotEmpty()) uncommented.replace(declaration, " ") else ""
    return buildList {
      for ((name, type) in declared.toList().sortedBy { it.first }) {
        val uploadTypes = uploads[name]
        when {
          uploadTypes == null && (name !in unusedDeclarations || Regex("""\b${Regex.escape(name)}\b""").containsMatchIn(body)) ->
            add("Missing uniform: $name ($type)")
          uploadTypes != null && uploadTypes != setOf(type) -> add("Uniform type mismatch: $name declared $type, uploaded $uploadTypes")
        }
      }
      for (name in (uploads.keys - declared.keys).sorted()) add("Undeclared upload: $name (${uploads.getValue(name)})")
      for (name in (unusedDeclarations - declared.keys).sorted()) add("Stale unused declaration: $name")
    }
  }
}
