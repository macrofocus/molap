/*
 * Copyright (c) 2024 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.typemap

/**
 * Thrown when a text cannot be read as a value of the type asked for.
 *
 * @author Luc Girardin
 */
class InvalidValueException(message: String?, cause: Throwable?) : Exception(message, cause)