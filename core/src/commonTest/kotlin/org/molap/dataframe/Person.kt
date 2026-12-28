/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

data class Person(val name: String, val age: Int, val city: String, val comment: String? = null) {
    fun isAdult() = age >= 18
}