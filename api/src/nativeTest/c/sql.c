/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

/* A test of SQL in the C library: cc sql.c -I../../../include -L<lib> -lmolap -Wl,-rpath,<lib> && ./a.out */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "molap.h"

#define CHECK(x) do { if (!(x)) { fprintf(stderr, "FAILED %s: %s\n", #x, molap_last_error() ? molap_last_error() : ""); return 1; } } while (0)

int main(void) {
    molap_frame *sales = molap_read_csv("city,product,price,quantity\nZurich,apple,1.5,10\nZurich,pear,2.0,4\n"
                                        "Bern,apple,1.2,7\nGeneva,pear,2.5,\nBern,pear,2.1,3\n", ',');
    molap_frame *cities = molap_read_csv("name,country\nZurich,CH\nBern,CH\nParis,FR\n", ',');
    CHECK(sales != NULL && cities != NULL);

    /* one frame, the table self */
    molap_frame *revenue = molap_sql(sales, "SELECT city, SUM(price * quantity) AS revenue, COUNT(*) AS n FROM self "
                                            "GROUP BY city ORDER BY revenue DESC");
    CHECK(revenue != NULL);
    CHECK(molap_height(revenue) == 3 && molap_width(revenue) == 3);
    char *text = molap_to_text(revenue, 10);
    printf("%s", text);
    molap_string_free(text);
    double r[3];
    uint8_t valid[3];
    CHECK(molap_column_f64(revenue, "revenue", r, valid) == 0);
    /* Zurich 15 + 8, Bern 8.4 + 6.3, Geneva null (last) */
    CHECK(r[0] == 23.0 && r[1] > 14.69 && r[1] < 14.71 && valid[2] == 0);

    /* a context of several frames: the frames may be released once registered */
    molap_context *ctx = molap_context_new();
    CHECK(molap_context_register(ctx, "sales", sales) == 0);
    CHECK(molap_context_register(ctx, "cities", cities) == 0);
    molap_free(cities);
    char *tables = molap_context_tables(ctx);
    CHECK(strcmp(tables, "sales\ncities") == 0);
    molap_string_free(tables);
    molap_frame *joined = molap_context_execute(ctx, "SELECT c.country, SUM(s.quantity) AS units FROM sales s "
                                                     "LEFT JOIN cities c ON s.city = c.name GROUP BY c.country ORDER BY 1");
    CHECK(joined != NULL && molap_height(joined) == 2);
    int64_t offsets[3];
    char *countries = molap_column_str(joined, "country", offsets, valid);
    CHECK(strncmp(countries + offsets[0], "CH", 2) == 0 && valid[1] == 0);
    molap_string_free(countries);
    int64_t units[2];
    CHECK(molap_column_i64(joined, "units", units, NULL) == 0 && units[0] == 24);

    /* errors: NULL and the message with the position */
    CHECK(molap_context_execute(ctx, "SELECT nope FROM sales") == NULL);
    CHECK(strstr(molap_last_error(), "Unknown column 'nope'") != NULL);
    printf("error as expected: %s\n", molap_last_error());
    CHECK(molap_sql(sales, "SELECT city, ROW_NUMBER() OVER () FROM self") == NULL);
    printf("error as expected: %s\n", molap_last_error());

    CHECK(molap_context_unregister(ctx, "cities") == 1);
    CHECK(molap_context_unregister(ctx, "cities") == 0);
    CHECK(molap_context_execute(ctx, "SELECT * FROM cities") == NULL);

    molap_free(revenue); molap_free(joined); molap_free(sales);
    molap_context_free(ctx);
    printf("ok\n");
    return 0;
}
