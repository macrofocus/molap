/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

/* A smoke test of the C library: cc smoke.c -I../../../include -L<lib> -lmolap -Wl,-rpath,<lib> && ./a.out */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "molap.h"

#define CHECK(x) do { if (!(x)) { fprintf(stderr, "FAILED %s: %s\n", #x, molap_last_error() ? molap_last_error() : ""); return 1; } } while (0)

int main(void) {
    molap_frame *sales = molap_read_csv("city,product,price,quantity\nZurich,apple,1.5,10\nZurich,pear,2.0,4\n"
                                        "Bern,apple,1.2,7\nGeneva,pear,2.5,\nBern,pear,2.1,3\n", ',');
    CHECK(sales != NULL);
    CHECK(molap_height(sales) == 5 && molap_width(sales) == 4);

    molap_frame *revenue = molap_with_column(sales, "revenue", "price * quantity");
    molap_frame *big = molap_filter(revenue, "revenue > 8");
    CHECK(molap_height(big) == 2);

    const char *keys[] = {"city"};
    const char *aggs[] = {"sum(quantity) as units", "mean(price)", "count()"};
    molap_frame *grouped = molap_group_by(sales, keys, 1, aggs, 3);
    const char *by[] = {"city"};
    molap_frame *sorted = molap_sort(grouped, by, NULL, 1);
    char *text = molap_to_text(sorted, 10);
    printf("%s", text);
    molap_string_free(text);

    double units[3];
    uint8_t valid[3];
    CHECK(molap_column_f64(sorted, "units", units, valid) == 0);
    CHECK(units[0] == 10 && units[1] == 0 && units[2] == 14);

    int64_t offsets[4];
    char *cities = molap_column_str(sorted, "city", offsets, NULL);
    CHECK(strncmp(cities + offsets[1], "Geneva", (size_t) (offsets[2] - offsets[1])) == 0);
    molap_string_free(cities);

    CHECK(molap_filter(sales, "cost > 3") == NULL);
    printf("error as expected: %s\n", molap_last_error());

    int64_t length = 0;
    uint8_t *parquet = molap_to_parquet(sales, &length);
    molap_frame *back = molap_read_parquet(parquet, length);
    CHECK(back != NULL && molap_height(back) == 5);
    molap_bytes_free(parquet);

    molap_builder *b = molap_builder_new(3);
    double x[] = {1.5, 2.5, 3.5};
    uint8_t xv[] = {1, 0, 1};
    const char *names[] = {"a", NULL, "c"};
    CHECK(molap_builder_add_f64(b, "x", x, xv) == 0);
    CHECK(molap_builder_add_str(b, "s", names) == 0);
    molap_frame *built = molap_builder_finish(b);
    CHECK(built != NULL);
    text = molap_to_text(built, 10);
    printf("%s", text);
    molap_string_free(text);

    /* dates, date-times, fills of integers and booleans, clone, a builder left unfinished */
    int32_t days[3] = {0, 19000, -1};
    int64_t micros[3] = {1700000000123456LL, 0, -1};
    int32_t counts[3] = {1, 0, 3};
    uint8_t flags[3] = {1, 0, 0};
    uint8_t some[3] = {1, 0, 1};
    molap_builder *d = molap_builder_new(3);
    CHECK(molap_builder_add_date(d, "day", days, some) == 0);
    CHECK(molap_builder_add_datetime(d, "at", micros, NULL) == 0);
    CHECK(molap_builder_add_i32(d, "count", counts, some) == 0);
    CHECK(molap_builder_add_bool(d, "flag", flags, some) == 0);
    molap_frame *dated = molap_builder_finish(d);
    CHECK(dated != NULL);
    char *type = molap_column_type(dated, "day");
    CHECK(strcmp(type, "date") == 0);
    molap_string_free(type);
    int32_t days_back[3];
    int64_t micros_back[3];
    CHECK(molap_column_date(dated, "day", days_back, valid) == 0);
    CHECK(days_back[0] == 0 && days_back[2] == -1 && valid[1] == 0 && valid[2] == 1);
    CHECK(molap_column_datetime(dated, "at", micros_back, valid) == 0);
    CHECK(micros_back[0] == 1700000000123456LL && micros_back[2] == -1);
    molap_frame *recent = molap_filter(dated, "YEAR(day) >= 1970");
    CHECK(recent != NULL && molap_height(recent) == 1);
    molap_frame *filled = molap_fill_null_i64(dated, "count", 7);
    int32_t counts_back[3];
    CHECK(molap_column_i32(filled, "count", counts_back, valid) == 0 && counts_back[1] == 7 && valid[1] == 1);
    type = molap_column_type(filled, "count");
    CHECK(strcmp(type, "i32") == 0);
    molap_string_free(type);
    CHECK(molap_fill_null_f64(dated, "count", 2.5) == NULL);
    molap_frame *flagged = molap_fill_null_bool(dated, "flag", 1);
    uint8_t flags_back[3];
    CHECK(molap_column_bool(flagged, "flag", flags_back, valid) == 0 && flags_back[1] == 1);
    molap_frame *again = molap_clone(dated);
    CHECK(molap_height(again) == 3);
    molap_builder *unused = molap_builder_new(2);
    CHECK(molap_builder_add_i32(unused, "n", counts, NULL) == 0);
    CHECK(molap_builder_add_i32(unused, "n", counts, NULL) == -1);
    CHECK(molap_builder_add_i32(unused, "", counts, NULL) == -1);
    molap_builder_free(unused);
    CHECK(molap_builder_new(-1) == NULL);
    /* a value of another kind than the column's refused; dates filled with dates */
    CHECK(molap_fill_null_i64(dated, "flag", 1) == NULL);
    CHECK(molap_fill_null_bool(dated, "count", 1) == NULL);
    molap_frame *days_filled = molap_fill_null_date(dated, "day", 5);
    CHECK(molap_column_date(days_filled, "day", days_back, valid) == 0 && days_back[1] == 5 && valid[1] == 1);
    CHECK(molap_fill_null_date(dated, "count", 5) == NULL);
    molap_free(days_filled);

    molap_free(sales); molap_free(revenue); molap_free(big); molap_free(grouped); molap_free(sorted);
    molap_free(back); molap_free(built); molap_free(recent); molap_free(filled); molap_free(flagged); molap_free(again); molap_free(dated);
    char *v = molap_version();
    printf("ok, MOLAP %s\n", v);
    molap_string_free(v);
    return 0;
}
