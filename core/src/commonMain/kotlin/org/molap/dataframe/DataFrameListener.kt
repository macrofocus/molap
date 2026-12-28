/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * Told of the changes of a data frame.
 *
 * @param R the type of row keys
 * @param C the type of column keys
 * @author Luc Girardin
 */
interface DataFrameListener<R, C> {
    /**
     * Called whenever the structure or the values of the data frame changes.
     *
     * @param event the event that characterizes the change.
     */
    fun dataFrameChanged(event: DataFrameEvent<R, C>)
}
