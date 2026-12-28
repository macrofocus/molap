/*
 * Copyright (c) 2019 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.aggregation

import org.molap.aggregates.cuboid.Cuboid

/**
 * Computes an aggregate of the rows of a group ([Cuboid.getAggregate]).
 *
 * @author Luc Girardin
 */
interface AggregateSeriesFunction<T> {
    /** The aggregate of the [rows], the keys of rows of the data frame of the cube. */
    fun aggregate(cuboid: Cuboid, rows: Iterable<Any?>?): T
}