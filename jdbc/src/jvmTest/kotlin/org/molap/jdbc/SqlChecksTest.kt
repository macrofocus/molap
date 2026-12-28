/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The checks of the queries written by others: what they let through, what they refuse, and above all what one database
 * runs where another sees a text or a comment.
 *
 * @author Luc Girardin
 */
class SqlChecksTest {
    private fun assertAllowed(sql: String) {
        assertTrue(SqlChecks.isSingleQuery(sql), sql)
        assertEquals(emptyList(), SqlChecks.unsafeCalls(sql), sql)
    }

    /** [sql] calls [name], wherever it hides it. */
    private fun assertUnsafe(name: String, sql: String) {
        val calls = SqlChecks.unsafeCalls(sql)
        assertTrue(calls.any { name in it }, "$sql: $calls")
    }

    @Test
    fun ordinaryQueries() {
        assertAllowed("SELECT * FROM orders")
        assertAllowed("  (select 1);  ")
        assertAllowed("WITH a AS (SELECT 1) SELECT * FROM a;")
        assertAllowed("-- the orders; all of them\nSELECT * FROM orders /* not the 'others */ WHERE id = 1 -- it's done")
        assertAllowed("-- the orders\r\nSELECT *\r\nFROM orders -- all\r\n")
        assertAllowed("SELECT ';' AS semicolon, 'it''s; fine' AS text")
        assertAllowed("SELECT load, 'csvwrite(' AS text FROM grid -- file_write(")
        assertAllowed("SELECT commit, copy FROM log WHERE commit IS NOT NULL ORDER BY commit DESC")
        assertAllowed("SELECT \"order date\", [order date], `order date` FROM t")
        assertAllowed("SELECT a[1], ARRAY[1, 2], b::text, $1 FROM v\$session WHERE x > 1.5e3 AND y = 0x1F")
    }

    @Test
    fun ordinaryQueriesReadInMoreThanOneWay() {
        // Backslashes that no database takes for the end or the continuation of a text
        assertAllowed("SELECT 'C:\\data\\sales', 'a\\\\' FROM t WHERE name LIKE '\\d+'")
        // Texts and comments searched too, but nothing in them
        assertAllowed("SELECT 'C:\\data\\' AS folder FROM t")
        assertAllowed("SELECT 'it\\'s' FROM t")
        assertAllowed("--all of them\nSELECT * FROM t")
        assertAllowed("SELECT * FROM t # all of them")
        assertAllowed("SELECT ARRAY['a', 'b'], $\$it's$$, x // 2 FROM #recent")
    }

    @Test
    fun columnsNamedAsStatements() {
        assertAllowed("SELECT commit c, author a FROM log")
        assertAllowed("SELECT commit hash, count(*) FROM log GROUP BY commit")
        assertAllowed("SELECT * FROM commit c JOIN author a ON a.id = c.author")
        assertAllowed("SELECT \"Commit Date\", \"Put into\" FROM log")
        assertAllowed("SELECT [Commit Date], [Exec Sponsor] FROM [log]")
        assertAllowed("SELECT `Commit Message` FROM log")
    }

    @Test
    fun commentsOfEveryStyle() {
        assertAllowed("--------------------\n-- Create the list; look into it\n--------------------\nSELECT * FROM t")
        assertAllowed("-- report\r\r\nSELECT * FROM t")
        assertAllowed("/* files in /data/*.csv */ SELECT * FROM t")
        assertAllowed("SELECT * FROM audit WHERE action = ANY(ARRAY['create', 'update'])")
    }

    /** A query of a user, checked before its time limit applies: the time must stay in proportion to its length. */
    @Test
    fun longQueries() {
        val n = 200_000
        for (sql in listOf("SELECT " + "1".repeat(n), " ".repeat(n) + "SELECT 1", "SELECT 1;" + " ".repeat(n), "--\n".repeat(n / 3) + "SELECT 1")) {
            val start = System.nanoTime()
            SqlChecks.isSingleQuery(sql)
            SqlChecks.unsafeCalls(sql)
            val seconds = (System.nanoTime() - start) / 1e9
            // A fraction of a second; minutes when it grows with the square
            assertTrue(seconds < 20, "${sql.take(12)}…: $seconds s")
        }
    }

    @Test
    fun otherStatements() {
        for (sql in listOf(
            "", "DELETE FROM t", "SELECT 1; DROP TABLE t", "SELECT 1;;", "(DELETE FROM t)", "/* SELECT */ DROP TABLE t",
            "EXPLAIN SELECT 1", "\"SELECT\"; DROP TABLE t",
        )) assertFalse(SqlChecks.isSingleQuery(sql), sql)
    }

    @Test
    fun unsafeFunctions() {
        assertUnsafe("csvwrite", "SELECT CSVWRITE('/tmp/x.csv', 'SELECT 1')")
        assertUnsafe("file_write", "select file_write('x', '/tmp/x')")
        assertUnsafe("into", "SELECT * FROM t INTO OUTFILE '/tmp/x'")
        assertUnsafe("read_ndjson", "SELECT * FROM read_ndjson('/tmp/x')")
        assertUnsafe("read_csv_auto", "SELECT * FROM read_csv_auto('/tmp/x')")
        assertUnsafe("pg_read_binary_file", "SELECT pg_read_binary_file('x')")
        assertUnsafe("query_to_xml", "SELECT query_to_xml('SELECT pg_read' || '_file(1)', true, true, '')")
        assertUnsafe("copy", "SELECT 1; COPY t TO '/tmp/x'")
        // In a schema, quoted, or with a comment or a line before the parenthesis
        assertUnsafe("pg_read_file", "SELECT pg_catalog.pg_read_file('x')")
        assertUnsafe("pg_read_file", "SELECT pg_catalog . \"pg_read_file\" ('x')")
        assertUnsafe("pg_read_file", "SELECT 1 UNION SELECT\"pg_read_file\"('x')")
        assertUnsafe("pg_read_file", "SELECT pg_read_file/* */\n('x')")
        assertUnsafe("utl_http", "SELECT sys.utl_http.request('http://e/x') FROM dual")
        // Against a number
        assertUnsafe("into", "SELECT 1into outfile '/tmp/x'")
        assertUnsafe("into", "SELECT 1.into outfile '/tmp/x'")
        assertUnsafe("into", "SELECT 1einto x FROM t")
        assertUnsafe("into", "SELECT a=\$1into x FROM t")
        assertUnsafe("into", "SELECT a=0xinto x FROM t")
        assertUnsafe("into", "SELECT \\Ninto outfile '/tmp/x'")
        // Letters whose capitals are of ASCII, for H2
        assertUnsafe("csvwrite", "SELECT C\u017FVWRITE('/tmp/x', 'SELECT 1')")
        assertUnsafe("file_read", "SELECT \uFB01le_read('/tmp/x')")
        // A no-break space, a space for SQL Server
        assertUnsafe("openrowset", "SELECT * FROM openrowset\u00A0('x')")
    }

    /** SQL Server needs no semicolon between two statements. */
    @Test
    fun statementsWithoutSemicolon() {
        assertUnsafe("commit", "SELECT 1 COMMIT DROP TABLE t")
        assertUnsafe("commit", "SELECT 1 COMMIT TRAN DROP TABLE t")
        assertUnsafe("exec", "SELECT 1 EXEC sp_executesql N'DROP TABLE t'")
        assertUnsafe("exec", "SELECT 1 EXEC('DROP TABLE t')")
        assertUnsafe("exec", "SELECT 1 EXECUTE @p1")
        assertUnsafe("implicit_transactions", "SELECT 1 SET IMPLICIT_TRANSACTIONS OFF DROP TABLE t")
        assertUnsafe("implicit_transactions", "SELECT 1 SET ANSI_NULLS, IMPLICIT_TRANSACTIONS OFF DELETE FROM t")
        assertUnsafe("ansi_defaults", "SELECT 1 SET ANSI_DEFAULTS OFF DELETE FROM t")
        assertUnsafe("commit", "SELECT 1 DELETE FROM t COMMIT")
        assertUnsafe("commit", "SELECT 1 BEGIN DELETE FROM t COMMIT END")
        assertUnsafe("commit", "SELECT 1 DELETE FROM [from] COMMIT")
        assertUnsafe("exec", "SELECT 1 EXEC .sp_executesql N'DELETE FROM t'")
    }

    @Test
    fun backslashes() {
        // Standard SQL: '\' is a whole text
        assertUnsafe("pg_read_file", "SELECT '\\', pg_read_file('x') --'")
        assertFalse(SqlChecks.isSingleQuery("SELECT '\\'; COMMIT; DROP TABLE t; --'"))
        // MySQL: \' is a quote in the text
        assertUnsafe("load_file", "SELECT '\\'', load_file('x'), '")
        assertUnsafe("load_file", "SELECT \"\\\"'\", load_file('x') -- '")
        // PostgreSQL: in the texts with an E only
        assertUnsafe("pg_read_file", "SELECT E'\\'', '\\', pg_read_file('x') --'")
        assertFalse(SqlChecks.isSingleQuery("SELECT E'\\'', '\\'; DROP TABLE t --'"))
        assertUnsafe("pg_read_file", "SELECT E'a'\n'\\'', pg_read_file('x') --'")
    }

    @Test
    fun comments() {
        // Comments in comments, in PostgreSQL and SQL Server
        assertUnsafe("/* /*", "SELECT 1 /* /* */ ' */ , pg_read_file('x') --'")
        assertFalse(SqlChecks.isSingleQuery("/* /* */ SELECT 1 */ DROP TABLE t"))
        // The end of a line
        assertUnsafe("--", "SELECT 1 -- \r , pg_read_file('x')")
        assertFalse(SqlChecks.isSingleQuery("-- \rDELETE FROM t WHERE 1 IN (\nSELECT 1)"))
        // MySQL: not a comment without a space, comments that are run, and #
        assertUnsafe("load_file", "SELECT 1--load_file('x')")
        assertUnsafe("load_file", "SELECT 1 --\u00A0, load_file('x')\nFROM t")
        assertUnsafe("/*!", "SELECT 1 /*! , load_file('x') */")
        assertUnsafe("/*!", "SELECT 1 /*M!100100 , load_file('x') */")
        assertFalse(SqlChecks.isSingleQuery("/*!50000 CREATE TABLE x */ SELECT 1"))
        assertUnsafe("load_file", "SELECT 1 # '\n , load_file('x') # '")
        assertFalse(SqlChecks.isSingleQuery("SELECT 1 # '\n ; DROP TABLE t # '"))
        // Snowflake
        assertFalse(SqlChecks.isSingleQuery("SELECT 1 // '\n ; DROP TABLE t // '"))
    }

    @Test
    fun otherQuotes() {
        // Dollars, in PostgreSQL: any tag, but not within a name
        assertUnsafe("pg_read_file", "SELECT \$a1$ ' \$a1$, pg_read_file('x') --'")
        assertUnsafe("pg_read_file", "SELECT 1 AS a$$, pg_read_file('x') AS b$$")
        assertUnsafe("pg_read_file", "SELECT \$é$ ' \$é$, pg_read_file('x') --'")
        // Brackets: an array in PostgreSQL, a name in SQL Server
        assertUnsafe("pg_read_file", "SELECT ARRAY['a]', 'b'], pg_read_file('x') --'")
        assertUnsafe("openquery", "SELECT 1 AS [a]]'], * FROM openquery(s, 'x') --'")
        // Oracle
        assertUnsafe("utl_http", "SELECT q'[']', utl_http.request('x') FROM dual --'")
        // PostgreSQL: the codes of the characters of a name
        assertUnsafe("u&", "SELECT U&\"\\0070g_read_file\"('x')")
    }

    @Test
    fun codeOfStandardSql() {
        assertEquals("SELECT '',  a b  FROM t  ", SqlChecks.code("SELECT 'x', \"a b\" FROM t /* c */"))
    }
}
