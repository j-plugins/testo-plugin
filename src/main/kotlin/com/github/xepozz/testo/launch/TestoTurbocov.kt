package com.github.xepozz.testo.launch

import com.intellij.openapi.util.io.FileUtil
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * The php settings a turbocov run starts with. turbocov reads both when PHP starts or compiles a file, so they can only
 * be given as `-d` (or in php.ini), never set by Testo at run time.
 */
object TestoTurbocov {
    const val COLLECT_PATHS = "turbocov.collect_paths"
    const val BRANCHES = "turbocov.branches"

    /** The hint under the editors' collect-paths field. */
    const val COLLECT_PATHS_HINT =
        "turbocov.collect_paths as the interpreter sees it: paths joined with ':', or @file with one path per line. " +
            "Always passed when filled. Empty: the src paths of testo.php, else the working directory, unless the interpreter " +
            "sets it itself"

    /**
     * The settings for [selection]: [BRANCHES] when the run asks for branch or path coverage (without it turbocov falls
     * back to lines), and [COLLECT_PATHS] when [collectPaths] is given — null leaves it to the interpreter.
     */
    fun iniOptions(selection: TestoRunSelection, collectPaths: String?): List<Pair<String, String>> = buildList {
        if (TestoCoverageArguments.level(selection) in BRANCH_LEVELS) add(BRANCHES to "1")
        collectPaths?.takeIf { it.isNotEmpty() }?.let { add(COLLECT_PATHS to it) }
    }

    private val BRANCH_LEVELS = setOf("branch", "path")

    /** Whether [phpOptions], arguments to php itself, set [name] with `-d`: `-d name=…` or `-dname=…`. */
    fun setsOption(phpOptions: String?, name: String): Boolean {
        if (phpOptions.isNullOrBlank()) return false
        val words = phpOptions.trim().split(Regex("\\s+"))
        return words.withIndex().any { (i, word) ->
            val setting = when {
                word == "-d" -> words.getOrNull(i + 1)
                word.startsWith("-d") -> word.removePrefix("-d")
                else -> null
            }
            setting?.trim('"', '\'')?.substringBefore('=') == name
        }
    }

    /**
     * The local value of the php setting [name] in [phpInfo], the text `php -i` prints (`name => local => master`); null
     * when the setting is absent or has no value.
     */
    fun iniValue(phpInfo: String, name: String): String? = phpInfo.lineSequence()
        .firstNotNullOfOrNull { line -> line.trim().takeIf { it.startsWith("$name => ") }?.removePrefix("$name => ") }
        ?.substringBefore(" => ")?.trim()
        ?.takeIf { it.isNotEmpty() && it != "no value" }

    /**
     * The [COLLECT_PATHS] value: [field] as written when set; else [sources], the `src` paths testo.php names, as the
     * interpreter sees them; else [workingDirectory], which holds the sources of a project whose testo.php names none
     * this reader understands. turbocov runs on Linux and macOS only, so `:` joins the paths.
     */
    fun collectPaths(field: String, sources: List<String>, workingDirectory: String, toEnvironment: (String) -> String): String =
        field.trim().ifEmpty { sources.ifEmpty { listOf(workingDirectory) }.joinToString(":") { toEnvironment(it) } }

    /**
     * The `src` paths of the first `new ApplicationConfig(…)` in [configText], the text of the testo.php in
     * [configDirectory], as absolute local paths. A path is a string, `__DIR__`, or both joined with `.`; an entry of any
     * other shape is left out. Testo resolves a relative path against its working directory, here [workingDirectory].
     *
     * Read from the text rather than PHP's parse tree: what matters is a handful of literal shapes, and the text reads
     * the same in every IDE this plugin builds for.
     */
    fun sourcePaths(configText: String, configDirectory: String, workingDirectory: String): List<String> {
        val tokens = PhpTokens(configText).all()
        val start = tokens.indices.firstOrNull { i ->
            tokens[i] == Token.Name("new") && (tokens.getOrNull(i + 1) as? Token.Name)?.isClass("ApplicationConfig") == true &&
                tokens.getOrNull(i + 2) == Token.Punct('(')
        } ?: return emptyList()
        val src = argument(arguments(tokens, start + 2), "src", 0) ?: return emptyList()
        return pathList(src)
            .mapNotNull { expression -> path(expression, configDirectory) }
            .mapNotNull { resolve(it, workingDirectory) }
    }

    private sealed interface Token {
        data class Name(val text: String) : Token {
            fun isClass(short: String) = text.substringAfterLast('\\') == short
        }

        data class Str(val value: String) : Token
        data class Punct(val char: Char) : Token
        data object Other : Token
    }

    /** Just enough of PHP's tokens to read literals: names, plain strings, punctuation; comments are dropped. */
    private class PhpTokens(private val text: String) {
        private var at = 0

        fun all(): List<Token> = buildList {
            while (true) add(next() ?: break)
        }

        private fun next(): Token? {
            skipBlank()
            if (at >= text.length) return null
            val c = text[at]
            return when {
                c == '\'' -> quoted('\'')
                c == '"' -> quoted('"')
                c.isLetter() || c == '_' || c == '\\' -> {
                    val from = at
                    while (at < text.length && (text[at].isLetterOrDigit() || text[at] == '_' || text[at] == '\\')) at++
                    Token.Name(text.substring(from, at))
                }
                else -> Token.Punct(c).also { at++ }
            }
        }

        private fun skipBlank() {
            while (at < text.length) {
                when {
                    text[at].isWhitespace() -> at++
                    text.startsWith("//", at) || text[at] == '#' && !text.startsWith("#[", at) ->
                        at = text.indexOf('\n', at).let { if (it < 0) text.length else it }
                    text.startsWith("/*", at) -> at = text.indexOf("*/", at + 2).let { if (it < 0) text.length else it + 2 }
                    else -> return
                }
            }
        }

        /**
         * A string; a double-quoted one with `$` or `\` in it (`"$x"`, `"src\\"`) is [Token.Other], its value not worked
         * out here. Such a path is left out, which at worst makes turbocov collect the working directory.
         */
        private fun quoted(quote: Char): Token {
            val value = StringBuilder()
            var interpolated = false
            at++
            while (at < text.length && text[at] != quote) {
                val c = text[at]
                if (c == '\\' && at + 1 < text.length && (text[at + 1] == quote || text[at + 1] == '\\')) {
                    value.append(text[at + 1])
                    at += 2
                    continue
                }
                if (quote == '"' && (c == '$' || c == '\\')) interpolated = true
                value.append(c)
                at++
            }
            at++
            return if (interpolated) Token.Other else Token.Str(value.toString())
        }
    }

    /** The arguments of the call whose `(` is at [open], each as its tokens (with a `name:` prefix kept). */
    private fun arguments(tokens: List<Token>, open: Int): List<List<Token>> {
        val result = mutableListOf<List<Token>>()
        var current = mutableListOf<Token>()
        var depth = 0
        for (token in tokens.subList(open + 1, tokens.size)) {
            if (token is Token.Punct) {
                when (token.char) {
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> if (depth-- == 0) break
                    ',' -> if (depth == 0) {
                        result += current
                        current = mutableListOf()
                        continue
                    }
                }
            }
            current += token
        }
        if (current.isNotEmpty()) result += current
        return result
    }

    /** The argument named [name], or else the positional one at [index]; its tokens without the name. */
    private fun argument(arguments: List<List<Token>>, name: String, index: Int): List<Token>? {
        fun nameOf(argument: List<Token>): String? =
            (argument.getOrNull(0) as? Token.Name)?.text?.takeIf {
                argument.getOrNull(1) == Token.Punct(':') && argument.getOrNull(2) != Token.Punct(':')
            }
        arguments.firstOrNull { nameOf(it) == name }?.let { return it.drop(2) }
        return arguments.filter { nameOf(it) == null }.getOrNull(index)
    }

    /** The entries of a path list: `[…]`, `array(…)`, or `new FinderConfig(…)` with its `include`. */
    private fun pathList(expression: List<Token>): List<List<Token>> {
        val first = expression.firstOrNull()
        return when {
            first == Token.Punct('[') -> arguments(expression, 0)
            first == Token.Name("array") && expression.getOrNull(1) == Token.Punct('(') -> arguments(expression, 1)
            first == Token.Name("new") && (expression.getOrNull(1) as? Token.Name)?.isClass("FinderConfig") == true &&
                expression.getOrNull(2) == Token.Punct('(') ->
                argument(arguments(expression, 2), "include", 0)?.let(::pathList).orEmpty()
            else -> emptyList()
        }
    }

    /** A path made of strings and `__DIR__` joined with `.`, or null for anything else. */
    private fun path(expression: List<Token>, configDirectory: String): String? {
        if (expression.isEmpty()) return null
        val value = StringBuilder()
        expression.forEachIndexed { i, token ->
            val part = i % 2 == 0
            when {
                part && token is Token.Str -> value.append(token.value)
                part && token == Token.Name("__DIR__") -> value.append(configDirectory.trimEnd('/', '\\'))
                !part && token == Token.Punct('.') -> Unit
                else -> return null
            }
        }
        return value.toString().takeIf { it.isNotBlank() && expression.size % 2 == 1 }
    }

    private fun resolve(path: String, workingDirectory: String): String? = try {
        FileUtil.toSystemIndependentName(Path.of(workingDirectory).resolve(path).normalize().toString())
    } catch (_: InvalidPathException) {
        null
    }
}
