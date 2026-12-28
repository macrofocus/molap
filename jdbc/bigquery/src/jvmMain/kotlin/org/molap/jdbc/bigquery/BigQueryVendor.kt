/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.bigquery

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect

/**
 * Google BigQuery: the project as the database, signed in with the Application Default Credentials of the computer
 * (`gcloud auth application-default login`), unless the properties say otherwise; the driver (65 MB) downloaded.
 *
 * @author Luc Girardin
 */
class BigQueryVendor : JdbcVendor {
    override val id = "bigquery"
    override val title = "Google BigQuery"
    override val family = "bigquery"
    override val driverClass = "com.google.cloud.bigquery.jdbc.BigQueryDriver"
    override val driverDownload = "bigquery"
    override val urlPrefixes = listOf("jdbc:bigquery:")
    override val productNames = listOf("bigquery")
    override val needsHost = false
    override val dialect: SqlDialect = BigQueryDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() }
            ?: "jdbc:bigquery://https://www.googleapis.com/bigquery/v2:443;ProjectId=${settings.database.trim()};OAuthType=3"
}

/**
 * The SQL of Google BigQuery.
 *
 * @author Luc Girardin
 */
object BigQueryDialect : SqlDialect("bigquery") {
    override val systemSchemas: Set<String> = setOf("information_schema")

    override fun mean(expression: String): String = "AVG(CAST($expression AS FLOAT64))"

    override fun textLength(expression: String): String = "LENGTH($expression)"

    override fun binaryLength(expression: String): String = "BYTE_LENGTH($expression)"
}
