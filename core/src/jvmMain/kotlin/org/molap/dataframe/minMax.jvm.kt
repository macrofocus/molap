/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

// fmin and fmax on aarch64; on x86 several instructions each, slower than comparisons in lanes
internal actual val minMaxInstructions: Boolean = System.getProperty("os.arch") == "aarch64"
