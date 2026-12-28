/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jupyter

import org.jetbrains.kotlinx.jupyter.api.HTML
import org.jetbrains.kotlinx.jupyter.api.libraries.JupyterIntegration
import org.molap.dataframe.DataFrame
import org.molap.dataframe.toHtml

/**
 * MOLAP in a notebook: its packages imported, its data frames shown as HTML tables ([toHtml]).
 *
 * @author Luc Girardin
 */
class MolapJupyterIntegration : JupyterIntegration() {
    override fun Builder.onLoaded() {
        import("org.molap.dataframe.*")
        import("org.molap.csv.*")
        import("org.molap.json.*")
        render<DataFrame<*, *, *>> { HTML(it.toHtml()) }
    }
}
