// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.gradle

import java.util.Properties
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

// Add a fully qualified name only when the public value type is deliberately non-copyable.
private val NON_COPYABLE_POKO_TYPES = emptySet<String>()

private const val HAZE_PACKAGE = "dev.chrisbanes.haze"
private const val COMPOSE_STABLE = "androidx.compose.runtime.Stable"
private const val ROBOT_CONFIG = "org.robolectric.annotation.Config"
private val WHITESPACE = Regex("""\s+""")

internal fun KtFile.missingElseBranchNotes(): List<String> = collectDescendantsOfType<KtClass>().mapNotNull { type ->
  val additions = when {
    type.isEnum() -> "entries"
    type.isSealed() -> "subtypes"
    else -> return@mapNotNull null
  }
  if (!type.isPublicApi()) return@mapNotNull null

  val note = "Future minor releases may add $additions. Keep an `else` branch when you match exhaustively with `when`."
  val kdoc = type.docComment?.getDefaultSection()?.getContent()?.replace(WHITESPACE, " ").orEmpty()
  if (note in kdoc) null else "${type.name}: add this KDoc note: $note"
}

internal fun KtFile.missingPokoCopies(allowlist: Set<String> = NON_COPYABLE_POKO_TYPES): List<String> {
  val pokoNames = namesFor("$HAZE_PACKAGE.Poko")
  return collectDescendantsOfType<KtClass>().mapNotNull { type ->
    if (!type.isPublicApi() || !type.hasAnnotation(pokoNames)) return@mapNotNull null

    val name = type.fqName?.asString()
    val hasCopy = type.declarations.filterIsInstance<KtNamedFunction>().any {
      it.name == "copy" && it.receiverTypeReference == null && it.isPublicApi()
    }
    when {
      name in allowlist && hasCopy -> "$name declares a copy; remove it from NON_COPYABLE_POKO_TYPES"
      name !in allowlist && !hasCopy -> "$name must declare an explicit public copy function"
      else -> null
    }
  }
}

internal fun KtFile.invalidPublicPackage(): List<String> {
  val name = packageFqName.asString()
  if (name == HAZE_PACKAGE || name.startsWith("$HAZE_PACKAGE.")) return emptyList()
  if (declarations.none { it.isPublicApi() }) return emptyList()
  return listOf("public declarations in '${name.ifEmpty { "<root>" }}' must be in $HAZE_PACKAGE or a subpackage")
}

internal fun KtFile.unstableEffectRuntimes(): List<String> {
  val rendererNames = namesFor("$HAZE_PACKAGE.HazeEffectRenderer")
  val stableNames = namesFor(COMPOSE_STABLE)
  return collectDescendantsOfType<KtClass>().mapNotNull { type ->
    val implementsRenderer = type.superTypeListEntries.any {
      val superType = it.typeReference?.typeElement as? KtUserType
      superType?.nameWithoutArguments() in rendererNames
    }
    if (type.isInterface() || !implementsRenderer || type.hasAnnotation(stableNames)) {
      null
    } else {
      "${type.name}: effect runtimes implementing HazeEffectRenderer must be annotated @Stable"
    }
  }
}

internal fun KtFile.bannedAssertions(): List<String> = buildList {
  val banned = Regex(
    """(?:kotlin\.test\.assert\w*|org\.junit\.jupiter\.api\.assert\w*|""" +
      """(?:org\.junit\.Assert|org\.junit\.jupiter\.api\.Assertions|junit\.framework\.Assert|com\.google\.common\.truth)(?:\.\w+)*)""",
  )
  val assertionPackages = setOf("kotlin.test", "org.junit", "org.junit.jupiter.api", "junit.framework")
  for (directive in importDirectives) {
    val name = directive.importedFqName?.asString().orEmpty()
    if (banned.matches(name) || (name in assertionPackages && directive.isAllUnder)) {
      add("${lineOf(directive.textOffset)}: use explicit AssertK assertion imports (${directive.text})")
    }
  }

  val qualifiedNames = collectDescendantsOfType<KtDotQualifiedExpression>().map {
    val selector = (it.selectorExpression as? KtCallExpression)?.calleeExpression ?: it.selectorExpression
    it to "${it.receiverExpression.text}.${selector?.text}".replace(WHITESPACE, "")
  } + collectDescendantsOfType<KtUserType>().map { it to it.nameWithoutArguments() }
  for ((reference, name) in qualifiedNames) {
    if (name != null && banned.matches(name) && reference.parents.none { it is KtImportDirective }) {
      add("${lineOf(reference.textOffset)}: use AssertK instead of $name")
    }
  }

  val equalityNames = namesFor("assertk.assertions.isEqualTo")
  val replacements = mapOf("true" to "isTrue()", "false" to "isFalse()", "null" to "isNull()")
  for (call in collectDescendantsOfType<KtCallExpression>()) {
    if (call.calleeExpression?.text !in equalityNames) continue
    val argument = KtPsiUtil.deparenthesize(call.valueArguments.singleOrNull()?.getArgumentExpression())?.text
    val replacement = replacements[argument] ?: continue
    add("${lineOf(call.textOffset)}: use $replacement instead of isEqualTo($argument)")
  }
}.distinct()

internal fun KtFile.robolectricSdkViolations(constants: Map<String, Int> = emptyMap()): List<String> {
  val configNames = namesFor(ROBOT_CONFIG)
  return collectDescendantsOfType<KtAnnotationEntry> { it.typeReference?.text in configNames }.flatMap { config ->
    val sdk = config.valueArguments.firstOrNull { it.getArgumentName()?.asName?.asString() == "sdk" }
      ?: return@flatMap emptyList()
    val list = sdk.getArgumentExpression() as? KtCollectionLiteralExpression
      ?: return@flatMap listOf("${lineOf(sdk.asElement().textOffset)}: use an SDK array literal in @Config")
    list.getInnerExpressions().mapNotNull { expression ->
      val value = expression.text
      val level = value.toIntOrNull() ?: value.toQualifiedNames(this).firstNotNullOfOrNull { constants[it] }
      unsupportedSdk(value, level)?.let { "${lineOf(expression.textOffset)}: $it" }
    }
  }
}

internal fun KtFile.integerConstants(): Map<String, Int> = declarations.filterIsInstance<KtProperty>()
  .filter { it.hasModifier(KtTokens.CONST_KEYWORD) }
  .mapNotNull { property ->
    val level = property.initializer?.text?.toIntOrNull() ?: return@mapNotNull null
    property.fqName?.asString()?.let { it to level }
  }.toMap()

internal fun robolectricPropertiesViolations(source: String): List<String> {
  val properties = Properties().apply { load(source.reader()) }
  val sdk = properties.getProperty("sdk") ?: return emptyList()
  return sdk.split(',').mapNotNull { value ->
    val token = value.trim()
    unsupportedSdk(token, token.toIntOrNull())
  }
}

private fun unsupportedSdk(value: String, level: Int?): String? = when {
  level == null -> "cannot verify Robolectric SDK '$value'; use an integer or an integer constant from the same module"
  level !in Versions.ROBOLECTRIC_SDKS -> "Robolectric SDK $level is missing from Versions.ROBOLECTRIC_SDKS"
  else -> null
}

internal fun bareChangelogReferences(source: String): List<String> {
  val inlineLink = Regex("""(?<!\\)\[(?:\\.|[^\[\]])+\]\((?:<[^>]+>|[^\s()]+)(?:\s+(?:"[^"]*"|'[^']*'|\([^)]*\)))?\s*\)""")
  val issueReference = Regex("""#\d+\b""")
  return source.lineSequence().flatMapIndexed { index, line ->
    issueReference.findAll(inlineLink.replace(line, "")).map { "${index + 1}: link ${it.value} explicitly" }
  }.toList()
}

private fun KtFile.namesFor(fqName: String): Set<String> = buildSet {
  add(fqName)
  val packageName = fqName.substringBeforeLast('.')
  val short = fqName.substringAfterLast('.')
  if (packageFqName.asString() == packageName) add(short)
  for (directive in importDirectives) {
    val imported = directive.importedFqName?.asString()
    if (imported == fqName) add(directive.aliasName ?: short)
    if (imported == packageName && directive.isAllUnder) add(short)
  }
}

private fun String.toQualifiedNames(file: KtFile): List<String> = buildList {
  add(this@toQualifiedNames)
  for (directive in file.importDirectives) {
    val imported = directive.importedFqName?.asString() ?: continue
    when {
      directive.isAllUnder -> add("$imported.${this@toQualifiedNames}")
      (directive.aliasName ?: imported.substringAfterLast('.')) == this@toQualifiedNames -> add(imported)
    }
  }
  add("${file.packageFqName.asString()}.${this@toQualifiedNames}")
}

private fun KtAnnotated.hasAnnotation(names: Set<String>): Boolean = annotationEntries.any { it.typeReference?.text in names }

private fun KtUserType.nameWithoutArguments(): String? {
  val name = referencedName ?: return null
  return qualifier?.let { "${it.nameWithoutArguments()}.$name" } ?: name
}

private fun KtDeclaration.isPublicApi(): Boolean = (sequenceOf(this) + parents.filterIsInstance<KtDeclaration>()).all {
  !it.hasModifier(KtTokens.PRIVATE_KEYWORD) &&
    !it.hasModifier(KtTokens.INTERNAL_KEYWORD) &&
    !it.hasModifier(KtTokens.PROTECTED_KEYWORD) &&
    (it === this || it is KtClassOrObject)
}

private fun KtFile.lineOf(offset: Int): Int = viewProvider.document?.getLineNumber(offset)?.plus(1) ?: 1
