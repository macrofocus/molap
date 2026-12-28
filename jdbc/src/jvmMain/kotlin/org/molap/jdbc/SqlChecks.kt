/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

/**
 * Checks of the SQL that comes from elsewhere than the keyboard of the user running it: the queries kept in documents,
 * those written in a browser for a server. A backstop only: the user of the
 * connection, its rights, and a transaction rolled back remain what keeps a database unchanged.
 *
 * The databases do not agree on where a text or a comment ends: `'\'` is a whole text in standard SQL, the beginning of one
 * in MySQL. What one of them takes for a text, another runs. The checks do not know the database, so when a query has
 * something read in more than one way, they search all of it, its texts and comments included. A harmless query may then
 * be refused, for a word in one of its texts.
 *
 * @author Luc Girardin
 */
object SqlChecks {
    /**
     * [sql] as code, read as standard SQL: its comments removed, its string literals (`'…'`, `$$…$$`) emptied, its quoted
     * identifiers (`"…"`, `` `…` ``, `[…]`) unquoted, so that what is searched in it is what the database runs.
     */
    fun code(sql: String): String = read(sql).code

    /**
     * Whether [sql] is one statement reading rows: SELECT or WITH first (after comments and parentheses), nothing after
     * its semicolon.
     */
    fun isSingleQuery(sql: String): Boolean {
        val reading = read(sql)
        if (reading.refused.isNotEmpty()) return false
        val first = reading.code.trim().trimStart('(', ' ', '\t', '\n', '\r').takeWhile { it.isLetter() }.lowercase()
        val statements = if (reading.ambiguous) sql else reading.code
        return (first == "select" || first == "with") && ';' !in statements.trimEnd().removeSuffix(";")
    }

    /**
     * The functions and clauses of [sql] that reach the files of the computer of the database, its programs or other
     * servers, that write (`SELECT … INTO`), or that end the transaction, as named in it, with the comments that some
     * databases run (`/*! … */`): empty when it uses none.
     */
    fun unsafeCalls(sql: String): List<String> {
        val reading = read(sql)
        val found = ArrayList<String>(reading.refused)
        val code = separateNumbers(reading.code)
        val clauses = separateNumbers(reading.clauses)
        FUNCTION_CALLS.mapNotNullTo(found) { it.find(code)?.value }
        CLAUSE_WORDS.mapNotNullTo(found) { it.find(clauses)?.value }
        STATEMENT.findAll(clauses).firstOrNull { !isColumn(clauses, it.range) }?.let { found += it.value }
        if (reading.ambiguous) {
            val all = separateNumbers(sql.replace("\\N", " "))
            UNSAFE_WORDS.mapNotNullTo(found) { it.find(all)?.value }
            if (';' in sql) UNSAFE_STATEMENT_WORDS.mapNotNullTo(found) { it.find(all)?.value }
        }
        return found.map { it.replace(Regex("\\s+"), " ").trim(' ', ';', '(', '.').lowercase() }.distinct()
    }

    /**
     * A query read as standard SQL: its [code], the same with a placeholder for each quoted name ([clauses]: a name in
     * quotes is never a clause), whether a database may read it otherwise ([ambiguous]), and what is [refused] whatever the
     * rest, as it can change even how the query begins.
     */
    private class Reading(val code: String, val clauses: String, val ambiguous: Boolean, val refused: List<String>)

    private fun read(sql: String): Reading {
        val code = StringBuilder(sql.length)
        val clauses = StringBuilder(sql.length)
        val out = Both(code, clauses)
        val refused = LinkedHashSet<String>()
        var ambiguous = false
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            when {
                c == '-' && sql.startsWith("--", i) -> {
                    val end = sql.indexOf('\n', i).let { if (it < 0) sql.length else it }
                    // MySQL: a comment only when a space follows, of ASCII (a ruler of dashes ends with one)
                    var j = i + 2
                    while (j < end && sql[j] == '-') j++
                    if (j < end && sql[j] > ' ' && sql[j] != '\u007F') ambiguous = true
                    // PostgreSQL ends it at a carriage return too, and others at other ends of line
                    // (those just before the line feed end it all the same)
                    var last = end
                    while (last > i + 2 && sql[last - 1] == '\r') last--
                    if ((i + 2 until last).any { sql[it] in LINE_ENDS }) refused += "--"
                    i = end
                    out.append(' ')
                }
                c == '/' && sql.startsWith("/*", i) -> {
                    val end = sql.indexOf("*/", i + 2).let { if (it < 0) sql.length else it }
                    val comment = sql.substring(i + 2, end)
                    // MySQL and MariaDB run these
                    if (comment.startsWith("!") || comment.startsWith("M!", ignoreCase = true)) refused += "/*!"
                    // Comments in comments: in PostgreSQL and SQL Server, not in MySQL and Oracle. Without a second end, the
                    // former see a comment that does not end, and run nothing
                    if ("/*" in comment && sql.indexOf("*/", end + 2) >= 0) refused += "/* /*"
                    i = minOf(end + 2, sql.length)
                    out.append(' ')
                }
                c == '\'' || c == '"' -> {
                    // A quote twice is one of the text, which begins another here: the same end. After a backslash, it is one in
                    // MySQL, BigQuery… and in the E'…' of PostgreSQL; BigQuery also has '''…''', and Oracle q'[…]'
                    val end = sql.indexOf(c, i + 1).let { if (it < 0) sql.length else it }
                    if (backslashesBefore(sql, i + 1, end) % 2 == 1) ambiguous = true
                    if (sql.startsWith("$c$c$c", i)) ambiguous = true
                    if (c == '\'') {
                        if (wordBefore(sql, i) in ORACLE_QUOTES) ambiguous = true
                        out.append("''")
                    } else {
                        // PostgreSQL: a name written with the codes of its characters
                        if (i >= 2 && sql[i - 1] == '&' && sql[i - 2].lowercaseChar() == 'u') refused += "u&\""
                        code.append(' ').append(sql, i + 1, end).append(' ')
                        clauses.append(NAME)
                    }
                    i = end + 1
                }
                c == '`' || c == '[' -> {
                    // Quotes for some; for others an operator, or the index of an array
                    val close = if (c == '[') ']' else c
                    val end = sql.indexOf(close, i + 1).let { if (it < 0) sql.length else it }
                    val name = sql.substring(i + 1, end)
                    if (name.any { it in "'\"`[;$#\\" } || "--" in name || "/*" in name || "//" in name || sql.startsWith("]]", end)) ambiguous = true
                    code.append(' ').append(name).append(' ')
                    clauses.append(NAME)
                    i = end + 1
                }
                c == '$' && DOLLAR_QUOTE.matchAt(sql, i) != null -> {
                    // A text in PostgreSQL, H2 and DuckDB, but not within a name (a$$); part of a name in MySQL and Oracle
                    ambiguous = true
                    val tag = DOLLAR_QUOTE.matchAt(sql, i)!!.value
                    if (i > 0 && isNamePart(sql[i - 1])) {
                        out.append(tag)
                        i += tag.length
                    } else {
                        i = sql.indexOf(tag, i + tag.length).let { if (it < 0) sql.length else it + tag.length }
                        out.append("''")
                    }
                }
                c == '\\' && sql.startsWith("\\N", i) -> {
                    // NULL in MariaDB, whatever follows
                    ambiguous = true
                    out.append(NAME)
                    i += 2
                }
                else -> {
                    when {
                        // Comments of MySQL and of Snowflake; and what no database has in its code
                        c == '#' || c == '\\' || c == '/' && sql.startsWith("//", i) -> ambiguous = true
                        c == '\u0000' -> refused += "\\0"
                    }
                    out.append(if (isBlank(c) && c != '\n') ' ' else c)
                    i++
                }
            }
        }
        return Reading(code.toString(), clauses.toString(), ambiguous, refused.toList())
    }

    /** Whether a database may take [c] for a space (SQL Server: the no-break and the wide ones too). */
    private fun isBlank(c: Char): Boolean = c <= ' ' || c == '\u007F' || c.isWhitespace() || Character.isSpaceChar(c)

    private fun isNamePart(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '$'

    /** The number of backslashes that end the text of [sql] from [start] to [end]. */
    private fun backslashesBefore(sql: String, start: Int, end: Int): Int {
        var i = end
        while (i > start && sql[i - 1] == '\\') i--
        return end - i
    }

    /** The word that ends just before [end], in lower case. */
    private fun wordBefore(sql: String, end: Int): String {
        var i = end
        while (i > 0 && isNamePart(sql[i - 1])) i--
        return sql.substring(i, end).lowercase()
    }

    /**
     * [text] with a space between a number and the word written against it (`1into`, and `1einto`, `$1into`, `0xinto` in SQL
     * Server), in capitals, as H2 reads names: a letter such as ſ has a capital of ASCII.
     */
    private fun separateNumbers(text: String): String = NUMBER.replace(text.uppercase()) { it.value + " " }

    /** The placeholder of a quoted name. */
    private const val NAME = " _ "

    /** Writes to two texts at once. */
    private class Both(private val first: StringBuilder, private val second: StringBuilder) {
        fun append(text: String) {
            first.append(text)
            second.append(text)
        }

        fun append(c: Char) {
            first.append(c)
            second.append(c)
        }
    }

    /** Whether the word at [range] can only be a column or a table, not a statement, by what stands before or after it. */
    private fun isColumn(text: String, range: IntRange): Boolean {
        var i = range.first
        while (i > 0 && text[i - 1] <= ' ') i--
        if (i > 0 && text[i - 1] in ",(=<>+-/%|&!~^") return true
        if (wordBefore(text, i) in BEFORE_A_COLUMN) return true
        return AFTER_A_COLUMN.matchAt(text, range.last + 1) != null
    }

    private val BEFORE_A_COLUMN = setOf(
        "select", "distinct", "from", "join", "where", "by", "and", "or", "not", "when", "then", "as", "having", "in", "like", "between",
    )

    /** Never after COMMIT or EXEC: operators, and the reserved words of SQL Server that begin no statement (no label either). */
    private val AFTER_A_COLUMN = Regex(
        "(?i)\\s*(?:[=<>!,)+%|]|(?:from|as|and|or|is|in|not|like|between|order|group|having|where|asc|desc|union|except|intersect|" +
            "join|inner|left|right|full|cross|on|collate|over|then|when)\\b)"
    )

    /** The statements that SQL Server runs after a query without a semicolon, and that a rollback does not undo. */
    private val STATEMENT = Regex("(?i)(?<![A-Za-z0-9_$.])(?:commit|exec(?:ute)?)(?![A-Za-z0-9_$])")

    private val LINE_ENDS = setOf('\r', '\u000B', '\u000C', '\u0085', '\u2028', '\u2029')

    private val ORACLE_QUOTES = setOf("q", "nq")

    private val DOLLAR_QUOTE = Regex("""\$[\p{L}\p{N}_]*\$""")

    // Possessive, as the others that repeat: the time stays in proportion to the length of the query
    private val NUMBER = Regex("(?<![\\p{L}0-9_$])\\$?(?:0[xX][0-9a-fA-F]*+|(?:[0-9]++(?:\\.[0-9]*+)?|\\.[0-9]++)(?:[eE][+-]?[0-9]++|[eE])?)(?=[A-Za-z_])")

    /** Functions, by database: H2, DuckDB, PostgreSQL, MySQL/MariaDB, SQL Server, SQLite, Oracle. */
    private val FUNCTIONS = listOf(
        "csvwrite", "csvread", "file_write", "file_read", "link_schema", "runscript",
        "read_(?:text|blob|csv|json|ndjson|parquet|xlsx)\\w*", "parquet_scan", "sniff_csv", "st_read",
        "pg_read_\\w*file", "pg_ls_\\w*dir", "pg_stat_file", "lo_import", "lo_export", "dblink\\w*",
        // Runs the query written in a text
        "query_to_xml\\w*",
        "load_file", "sys_exec", "sys_eval",
        "openrowset", "opendatasource", "openquery", "xp_cmdshell", "xp_dirtree", "xp_fileexist",
        "load_extension", "readfile", "writefile", "fts3_tokenizer",
        "utl_file", "utl_http", "dbms_java", "dbms_scheduler",
    )

    /** Clauses, and the settings and statements that SQL Server runs after a query without a semicolon. */
    private val CLAUSES = listOf(
        "into", "create\\s+alias", "script\\s+to",
        "implicit_transactions", "ansi_defaults", "(?:backup|restore)\\s+(?:database|log)",
    )

    /** Statements, first in a statement (a column may be called "load"). */
    private val STATEMENTS = listOf("copy", "attach", "install", "load", "pragma")

    /** Searched in the code: a function by its name followed by a parenthesis, alone or after its schema. */
    private val FUNCTION_CALLS: List<Regex> = FUNCTIONS.map { Regex("(?i)(?<![A-Za-z0-9_$])$it\\s*[.(]") }

    /** Searched in the code without its quoted names. */
    private val CLAUSE_WORDS: List<Regex> =
        CLAUSES.map { Regex("(?i)(?<![A-Za-z0-9_$.])$it(?![A-Za-z0-9_$])") } +
            STATEMENTS.map { Regex("(?i)(?:^|;)[\\s(]*+$it(?![A-Za-z0-9_$])") }

    /** Searched everywhere when the code is not certain: the words alone, as a comment may stand after them. */
    private val UNSAFE_WORDS: List<Regex> =
        (FUNCTIONS + listOf("into", "alias", "commit", "implicit_transactions", "ansi_defaults", "exec(?:ute)?", "backup", "restore"))
            .map { Regex("(?i)(?<![A-Za-z0-9_])$it(?![A-Za-z0-9_])") }

    private val UNSAFE_STATEMENT_WORDS: List<Regex> = STATEMENTS.map { Regex("(?i)(?<![A-Za-z0-9_])$it(?![A-Za-z0-9_])") }
}
