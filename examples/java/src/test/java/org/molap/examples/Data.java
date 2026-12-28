/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** The data of the examples: a small table of sales, in the resources of the tests. */
final class Data {
    private Data() {
    }

    /** The text of {@code sales.csv}: date, region, city, product, units, price (12 rows). */
    static String salesCsv() {
        return resource("sales.csv");
    }

    static String resource(String name) {
        try (InputStream in = Data.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) throw new IllegalStateException("No resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
