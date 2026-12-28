/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.collection.adjustOrPutValue
import org.molap.collection.adjustValue


/**
 * Counts the rows of each bin.
 *
 * @author Luc Girardin
 */
class DefaultReducer<Row, Bin> : Reducer<Row, Bin> {
    override fun add(sums: MutableMap<Bin, Double>, bin: Bin, row: Row): Double {
        return sums.adjustOrPutValue(bin, 1.0, 1.0)
    }

    override fun remove(sums: MutableMap<Bin, Double>, bin: Bin, row: Row): Double {
        return if (sums.get(bin)!! > 1.0) {
            sums.adjustValue(bin, -1.0)
            sums.get(bin)!!
        } else {
            sums.remove(bin)
            0.0
        }
    }

    override fun getNumber(row: Row): Number {
        return one
    }

    companion object {
        private val one: Number = 1
    }
}