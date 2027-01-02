/*
 * Copyright (c) 2027 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

/*
 * What the C library refuses rather than give made-up values, and files with any name:
 * cc checks.c -I../../../include -L<lib> -lmolap -Wl,-rpath,<lib> && ./a.out
 */
#include <math.h>
#ifndef _WIN32
#include <pthread.h>
#include <sys/stat.h>
#include <unistd.h>
#endif
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "molap.h"

static int failures = 0;
#define CHECK(x) do { if (!(x)) { failures++; fprintf(stderr, "FAILED line %d: %s (%s)\n", __LINE__, #x, molap_last_error() ? molap_last_error() : ""); } } while (0)
#define REFUSED(x, part) do { CHECK(x); CHECK(molap_last_error() && strstr(molap_last_error(), part)); } while (0)

static int is_type(const molap_frame *frame, const char *column, const char *type) {
    char *t = molap_column_type(frame, column);
    int same = t && strcmp(t, type) == 0;
    if (!same) fprintf(stderr, "%s is %s\n", column, t ? t : "NULL");
    molap_string_free(t);
    return same;
}

static void values_of_another_type(void) {
    molap_frame *f = molap_read_csv("name,whole,part,large,flag,day\na,1,1.5,5000000000,true,2026-01-02\nb,2,2.0,1,false,2026-01-03\nc,,,,,\n", ',');
    CHECK(f && molap_height(f) == 3);
    double d[3]; int32_t i[3]; int64_t l[3]; uint8_t b[3], valid[3];
    REFUSED(molap_column_f64(f, "name", d, valid) == -1, "'name'");
    REFUSED(molap_column_i32(f, "name", i, valid) == -1, "'name'");
    REFUSED(molap_column_i64(f, "name", l, valid) == -1, "'name'");
    REFUSED(molap_column_bool(f, "name", b, valid) == -1, "'name'");
    REFUSED(molap_column_bool(f, "whole", b, valid) == -1, "'whole'");
    REFUSED(molap_column_i32(f, "part", i, valid) == -1, "1.5");
    REFUSED(molap_column_i64(f, "part", l, valid) == -1, "1.5");
    REFUSED(molap_column_i32(f, "large", i, valid) == -1, "5000000000");
    REFUSED(molap_column_f64(f, "missing", d, valid) == -1, "missing");
    CHECK(molap_column_f64(f, "whole", d, valid) == 0 && d[1] == 2 && valid[1] == 1 && valid[2] == 0 && isnan(d[2]));
    CHECK(molap_column_i64(f, "whole", l, valid) == 0 && l[0] == 1 && valid[2] == 0);
    CHECK(molap_column_i64(f, "large", l, valid) == 0 && l[0] == 5000000000LL);
    CHECK(molap_column_f64(f, "large", d, NULL) == 0 && d[0] == 5e9);
    CHECK(molap_column_bool(f, "flag", b, valid) == 0 && b[0] == 1 && b[1] == 0 && valid[2] == 0);
    molap_frame *whole = molap_filter(f, "part = 2.0");
    CHECK(molap_column_i32(whole, "part", i, valid) == 0 && i[0] == 2);
    molap_free(whole);
    REFUSED(molap_fill_null_i64(f, "whole", 5000000000LL) == NULL, "5000000000");
    molap_frame *filled = molap_fill_null_i64(f, "large", 5000000001LL);
    CHECK(filled && molap_column_i64(filled, "large", l, valid) == 0 && l[2] == 5000000001LL);
    molap_free(filled);
    molap_free(f);
}

static void numbers_of_rows(void) {
    molap_frame *f = molap_read_csv("x\n1\n2\n3\n", ',');
    int64_t many = (1LL << 32) + 1; /* 1 by its low bits */
    molap_frame *all[] = {molap_head(f, many), molap_tail(f, many), molap_slice(f, 0, many)};
    for (int i = 0; i < 3; i++) { CHECK(molap_height(all[i]) == 3); molap_free(all[i]); }
    molap_frame *none = molap_slice(f, many, 1);
    CHECK(none && molap_height(none) == 0);
    molap_frame *two = molap_slice(f, 1, INT64_MAX);
    CHECK(two && molap_height(two) == 2);
    molap_free(none); molap_free(two);
    REFUSED(molap_head(f, -1) == NULL, "negative");
    REFUSED(molap_tail(f, INT64_MIN) == NULL, "negative");
    REFUSED(molap_slice(f, -1, 2) == NULL, "negative");
    REFUSED(molap_slice(f, 1, -1) == NULL, "negative");
    molap_free(f);
}

static void columns_of_the_same_name(void) {
    molap_frame *f = molap_read_csv("id,x\n1,2\n", ',');
    molap_frame *g = molap_read_csv("id,x\n1,3\n", ',');
    const char *on[] = {"id"};
    REFUSED(molap_rename(f, "x", "id") == NULL, "id");
    REFUSED(molap_join(f, g, on, NULL, 1, "inner", "") == NULL, "x");
    REFUSED(molap_melt(f, on, 1, NULL, 0, "id", "value") == NULL, "id");
    REFUSED(molap_melt(f, on, 1, NULL, 0, "name", "name") == NULL, "name");
    molap_frame *same = molap_rename(f, "x", "x");
    CHECK(same && molap_width(same) == 2);
    molap_free(same); molap_free(f); molap_free(g);
}

static void types_without_values(void) {
    for (int rows = 0; rows <= 2; rows += 2) {
        double d[2] = {0}; int32_t i[2] = {0}; int64_t l[2] = {0}; uint8_t b[2] = {0}, none[2] = {0};
        const char *s[2] = {NULL, NULL};
        molap_builder *builder = molap_builder_new(rows);
        CHECK(molap_builder_add_f64(builder, "f64", d, none) == 0 && molap_builder_add_i32(builder, "i32", i, none) == 0);
        CHECK(molap_builder_add_i64(builder, "i64", l, none) == 0 && molap_builder_add_bool(builder, "bool", b, none) == 0);
        CHECK(molap_builder_add_str(builder, "str", s) == 0 && molap_builder_add_date(builder, "date", i, none) == 0);
        CHECK(molap_builder_add_datetime(builder, "datetime", l, none) == 0);
        molap_frame *f = molap_builder_finish(builder);
        CHECK(f && molap_height(f) == rows);
        const char *types[] = {"f64", "i32", "i64", "bool", "str", "date", "datetime"};
        for (int t = 0; t < 7; t++) CHECK(is_type(f, types[t], types[t]));
        molap_frame *doubled = molap_with_column(f, "y", "i32 * 2");
        CHECK(doubled && molap_width(doubled) == 8);
        molap_frame *filled = molap_fill_null_i64(f, "i32", 7);
        CHECK(filled && molap_column_i32(filled, "i32", i, none) == 0 && (rows == 0 || i[1] == 7));
        /* a list of nulls has the type that its language gives it: it takes that of the value */
        molap_frame *other = molap_fill_null_f64(f, "str", 1.5);
        CHECK(other && is_type(other, "str", "f64") && molap_width(other) == 7);
        CHECK(other && molap_column_f64(other, "str", d, NULL) == 0 && (rows == 0 || d[1] == 1.5));
        molap_free(other); molap_free(filled); molap_free(doubled); molap_free(f);
    }
}

static void files(const char *folder) {
    /* Zürich and 東京 */
    const char *names[] = {"plain", "Z\xc3\xbcrich", "\xe6\x9d\xb1\xe4\xba\xac"};
    char path[1000];
    molap_frame *f = molap_read_csv("city,n\nZ\xc3\xbcrich,1\nBern,2\n", ',');
    for (int i = 0; i < 3; i++) {
        snprintf(path, sizeof path, "%s/%s.csv", folder, names[i]);
        CHECK(molap_write_csv_file(f, path) == 0);
        molap_frame *back = molap_read_csv_file(path, ',');
        CHECK(back && molap_height(back) == 2);
        molap_free(back);
        snprintf(path, sizeof path, "%s/%s.parquet", folder, names[i]);
        CHECK(molap_write_parquet_file(f, path) == 0);
        back = molap_read_parquet_file(path);
        CHECK(back && molap_height(back) == 2 && is_type(back, "n", "i32"));
        molap_free(back);
    }
    /* over 1 MiB, read in pieces */
    int32_t *n = malloc(300000 * sizeof(int32_t));
    for (int i = 0; i < 300000; i++) n[i] = i;
    molap_builder *b = molap_builder_new(300000);
    CHECK(molap_builder_add_i32(b, "n", n, NULL) == 0);
    molap_frame *large = molap_builder_finish(b);
    snprintf(path, sizeof path, "%s/%s-large.csv", folder, names[1]);
    CHECK(molap_write_csv_file(large, path) == 0);
    molap_frame *back = molap_read_csv_file(path, ',');
    memset(n, 0, 300000 * sizeof(int32_t));
    CHECK(back && molap_height(back) == 300000 && molap_column_i32(back, "n", n, NULL) == 0 && n[299999] == 299999);
    free(n); molap_free(large); molap_free(back);

    snprintf(path, sizeof path, "%s/none.csv", folder);
    REFUSED(molap_read_csv_file(path, ',') == NULL, "none.csv");
    REFUSED(molap_read_parquet_file(path) == NULL, "none.csv");
    REFUSED(molap_read_csv_file(folder, ',') == NULL, folder);
    snprintf(path, sizeof path, "%s/no/such/folder.csv", folder);
    REFUSED(molap_write_csv_file(f, path) == -1, "folder.csv");
    molap_free(f);
}

static void nul_characters(const char *folder) {
    molap_frame *named = molap_read_json("[{\"a\\u0000b\": 1, \"a\": 2}]");
    REFUSED(molap_column_name(named, 0) == NULL, "NUL");
    char *name = molap_column_name(named, 1);
    CHECK(name && strcmp(name, "a") == 0);
    molap_string_free(name); molap_free(named);
    molap_frame *f = molap_read_json("[{\"t\": \"a\\u0000b\", \"n\": 1}, {\"t\": \"c\", \"n\": 2}]");
    CHECK(f && molap_height(f) == 2);
    REFUSED(molap_to_csv(f) == NULL, "NUL");
    char *text = molap_to_text(f, 10);
    CHECK(text && strstr(text, "c"));
    molap_string_free(text);
    char *json = molap_to_json(f);
    CHECK(json && strstr(json, "\\u0000") && strstr(json, "\"c\""));
    molap_string_free(json);
    int64_t offsets[3];
    char *values = molap_column_str(f, "t", offsets, NULL);
    CHECK(values && offsets[1] == 3 && memcmp(values, "a\0bc", 4) == 0);
    molap_string_free(values);
    char path[1000];
    snprintf(path, sizeof path, "%s/nul.csv", folder);
    CHECK(molap_write_csv_file(f, path) == 0);
    molap_frame *back = molap_read_csv_file(path, ',');
    CHECK(back && molap_height(back) == 2);
    molap_free(back); molap_free(f);
}

static const char unsigned_parquet[] =
    "\x50\x41\x52\x31\x15\x04\x15\x30\x15\x2c\x4c\x15\x06\x15\x00\x12\x00\x00\x18\x00\x00\x0d\x01\x3c"
    "\xff\xff\xff\xff\xff\xff\xff\xff\x01\x00\x00\x00\x00\x00\x00\x00\x15\x06\x15\x0c\x15\x0c\x5c\x15"
    "\x08\x15\x02\x15\x08\x15\x10\x15\x04\x15\x00\x12\x1c\x36\x02\x28\x08\xff\xff\xff\xff\xff\xff\xff"
    "\xff\x18\x08\x00\x00\x00\x00\x00\x00\x00\x00\x11\x11\x00\x00\x00\x03\x0b\x02\x03\x24\x00\x15\x04"
    "\x19\x2c\x35\x00\x18\x06\x73\x63\x68\x65\x6d\x61\x15\x02\x00\x15\x04\x25\x02\x18\x03\x75\x36\x34"
    "\x25\x1c\x4c\xac\x13\x40\x12\x00\x00\x00\x16\x08\x19\x1c\x19\x1c\x26\x00\x1c\x15\x04\x19\x35\x00"
    "\x06\x10\x19\x18\x03\x75\x36\x34\x15\x02\x16\x08\x16\xb8\x01\x16\xb4\x01\x26\x50\x26\x08\x1c\x36"
    "\x02\x28\x08\xff\xff\xff\xff\xff\xff\xff\xff\x18\x08\x00\x00\x00\x00\x00\x00\x00\x00\x11\x11\x00"
    "\x19\x2c\x15\x04\x15\x00\x15\x02\x00\x15\x00\x15\x10\x15\x02\x00\x3c\x29\x06\x19\x26\x02\x06\x00"
    "\x00\x00\x16\xb8\x01\x16\x08\x26\x08\x16\xb4\x01\x00\x19\x1c\x18\x0c\x41\x52\x52\x4f\x57\x3a\x73"
    "\x63\x68\x65\x6d\x61\x18\xac\x01\x2f\x2f\x2f\x2f\x2f\x33\x67\x41\x41\x41\x41\x51\x41\x41\x41\x41"
    "\x41\x41\x41\x4b\x41\x41\x77\x41\x42\x67\x41\x46\x41\x41\x67\x41\x43\x67\x41\x41\x41\x41\x41\x42"
    "\x42\x41\x41\x4d\x41\x41\x41\x41\x43\x41\x41\x49\x41\x41\x41\x41\x42\x41\x41\x49\x41\x41\x41\x41"
    "\x42\x41\x41\x41\x41\x41\x45\x41\x41\x41\x41\x55\x41\x41\x41\x41\x45\x41\x41\x55\x41\x41\x67\x41"
    "\x42\x67\x41\x48\x41\x41\x77\x41\x41\x41\x41\x51\x41\x42\x41\x41\x41\x41\x41\x41\x41\x41\x45\x43"
    "\x45\x41\x41\x41\x41\x42\x77\x41\x41\x41\x41\x45\x41\x41\x41\x41\x41\x41\x41\x41\x41\x41\x4d\x41"
    "\x41\x41\x42\x31\x4e\x6a\x51\x41\x41\x41\x41\x47\x41\x41\x67\x41\x42\x41\x41\x47\x41\x41\x41\x41"
    "\x51\x41\x41\x41\x41\x41\x41\x41\x41\x41\x41\x3d\x00\x18\x20\x70\x61\x72\x71\x75\x65\x74\x2d\x63"
    "\x70\x70\x2d\x61\x72\x72\x6f\x77\x20\x76\x65\x72\x73\x69\x6f\x6e\x20\x32\x37\x2e\x30\x2e\x30\x19"
    "\x1c\x1c\x00\x00\x00\x6f\x01\x00\x00\x50\x41\x52\x31";

static void large_numbers(void) {
    molap_frame *f = molap_read_json("[{\"a\": 18446744073709551623, \"b\": 9223372036854775807, \"c\": 1e3}, {\"a\": 39457680698538991951, \"b\": -9223372036854775808, \"c\": 2}]");
    double d[2]; int64_t l[2];
    CHECK(is_type(f, "a", "f64") && molap_column_f64(f, "a", d, NULL) == 0 && d[0] == 18446744073709551623.0 && d[1] == 39457680698538991951.0);
    CHECK(is_type(f, "b", "i64") && molap_column_i64(f, "b", l, NULL) == 0 && l[0] == INT64_MAX && l[1] == INT64_MIN);
    CHECK(molap_column_f64(f, "c", d, NULL) == 0 && d[0] == 1000);
    molap_free(f);

    int32_t days[] = {2147483647, 0};
    molap_builder *b = molap_builder_new(2);
    CHECK(molap_builder_add_date(b, "day", days, NULL) == 0);
    f = molap_builder_finish(b);
    REFUSED(molap_column_datetime(f, "day", l, NULL) == -1, "'day'");
    molap_free(f);

    /* uint64: 0, 2^64 - 1, null, 1 */
    f = molap_read_parquet((const uint8_t *) unsigned_parquet, sizeof unsigned_parquet - 1);
    double u[4]; uint8_t valid[4];
    CHECK(f && is_type(f, "u64", "f64") && molap_column_f64(f, "u64", u, valid) == 0 && u[1] == 18446744073709551615.0 && valid[2] == 0 && u[3] == 1);
    molap_free(f);
}

/* as stpcpy, which Windows has not */
static char *append(char *to, const char *text) {
    size_t n = strlen(text);
    memcpy(to, text, n + 1);
    return to + n;
}

static char *nested(const char *before, const char *open, int depth, const char *inside, const char *close, const char *after) {
    size_t n = strlen(before) + depth * (strlen(open) + strlen(close)) + strlen(inside) + strlen(after) + 1;
    char *s = malloc(n), *p = s;
    p = append(p, before);
    for (int i = 0; i < depth; i++) p = append(p, open);
    p = append(p, inside);
    for (int i = 0; i < depth; i++) p = append(p, close);
    append(p, after);
    return s;
}

static void deep_expressions(void) {
    molap_frame *f = molap_read_csv("x\n1\n2\n", ',');
    int depths[] = {100, 400, 5000, 100000};
    for (int i = 0; i < 4; i++) {
        int good = depths[i] == 100;
        char *texts[] = {
            nested("", "(", depths[i], "x > 1", ")", ""), nested("", "ABS(", depths[i], "x", ")", " > 1"),
            nested("", "- ", depths[i], "x", "", " > 1"), nested("", "NOT ", depths[i], "(x > 1)", "", ""),
        };
        for (int t = 0; t < 4; t++) {
            molap_frame *g = molap_filter(f, texts[t]);
            if (good) CHECK(g && molap_height(g) == 1); else REFUSED(g == NULL, "Nested");
            molap_free(g); free(texts[t]);
        }
        char *queries[] = {
            nested("SELECT * FROM self WHERE ", "(", depths[i], "x > 1", ")", ""),
            nested("SELECT * FROM ", "(SELECT * FROM ", depths[i], "self WHERE x > 1", ")", ""),
        };
        for (int t = 0; t < 2; t++) {
            molap_frame *g = molap_sql(f, queries[t]);
            if (good) CHECK(g && molap_height(g) == 1); else REFUSED(g == NULL, "Nested");
            molap_free(g); free(queries[t]);
        }
    }
    molap_free(f);
}

#ifndef _WIN32
static void *write_late(void *path) {
    usleep(20000);
    FILE *file = fopen(path, "w");
    fputs("n\n1\n2\n", file);
    fclose(file);
    return NULL;
}

static void pipes(const char *folder) {
    char path[1000];
    snprintf(path, sizeof path, "%s/pipe-%d", folder, (int) getpid());
    CHECK(mkfifo(path, 0600) == 0);
    for (int i = 0; i < 20; i++) {
        pthread_t writer;
        pthread_create(&writer, NULL, write_late, path);
        molap_frame *f = molap_read_csv_file(path, ',');
        CHECK(f && molap_height(f) == 2);
        molap_free(f);
        pthread_join(writer, NULL);
    }
    unlink(path);
}
#endif

int main(int argc, char **argv) {
    const char *folder = argc > 1 ? argv[1] : ".";
    values_of_another_type();
    numbers_of_rows();
    columns_of_the_same_name();
    types_without_values();
    files(folder);
    nul_characters(folder);
    large_numbers();
    deep_expressions();
#ifndef _WIN32
    pipes(folder);
#endif
    CHECK(molap_read_parquet((const uint8_t *) "PAR1", -1) == NULL);
    char *v = molap_version();
    printf("%s, MOLAP %s\n", failures ? "FAILED" : "ok", v);
    molap_string_free(v);
    return failures != 0;
}
