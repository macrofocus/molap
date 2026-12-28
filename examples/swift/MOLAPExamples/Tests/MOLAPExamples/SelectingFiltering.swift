// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct SelectingFiltering {
    @Test func columns() throws {
        let sales = try sales()
        // tag::select-columns[]
        let slim = try sales.selecting("city", "units")
        let noDate = try sales.dropping("date")
        let renamed = try sales.renaming("units", to: "quantity")

        // the numeric columns, from the types of the columns
        let numeric = zip(sales.columns, sales.dtypes).filter { $0.1.isNumeric }.map(\.0)
        let numbers = try sales.selecting(numeric) // units, price
        // end::select-columns[]
        #expect(slim.columns == ["city", "units"])
        #expect(noDate.width == 5)
        #expect(numbers.columns == ["units", "price"])
        #expect(renamed.columns[4] == "quantity")
    }

    @Test func rows() throws {
        let sales = try sales()
        // tag::rows[]
        let firstThree = try sales.head(3)
        let lastTwo = try sales.tail(2)
        let skipTen = try sales.slice(offset: 10, length: 2)
        let city = try sales.strings("city")[0] // "Zurich"
        // end::rows[]
        #expect(firstThree.height == 3)
        #expect(try lastTwo.strings("city") == ["Lausanne", "Basel"])
        #expect(skipTen.height == 2)
        #expect(city == "Zurich")
    }

    @Test func filter() throws {
        let sales = try sales()
        // tag::filter[]
        let zurich = try sales.filter("city = 'Zurich'")
        let bigOrders = try sales.filter("units >= 5 AND product != 'Laptop'")
        // end::filter[]
        #expect(zurich.height == 3)
        #expect(try bigOrders.column("units", as: Int.self) == [10, 7, 5, 6, 8])
    }

    @Test func xs() throws {
        let sales = try sales()
        // tag::xs[]
        // the rows of the values given
        let zurichPhones = try sales.filter("city = 'Zurich' AND product = 'Phone'")
        // the rows of distinct values, the first of each
        let products = try sales.unique("product")
        // end::xs[]
        #expect(zurichPhones.height == 1)
        #expect(try products.strings("product") == ["Laptop", "Phone", "Tablet"])
    }
}
