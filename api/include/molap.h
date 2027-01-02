/*
 * molap.h: the C library of MOLAP, the data frame library of Macrofocus.
 *
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * A frame (molap_frame) is a handle to a MOLAP data frame: columns named by strings, rows by their position. Every
 * operation returns a new handle and leaves its input as it was; release each handle with molap_free (a frame derived
 * from another stays valid after that other is released). Expressions are in MOLAP's language:
 * "price > 100 AND city = 'Zurich'", "price * quantity", "IF quantity > 10 THEN 'bulk' ELSE 'retail'".
 *
 * Errors: a function returning a pointer returns NULL, one returning an int returns -1; molap_last_error() then gives
 * the message (owned by the library, valid until the next error on the same thread).
 *
 * Memory: strings returned (char *) are released with molap_string_free, bytes with molap_bytes_free. Arrays passed in
 * are copied; arrays to fill (out) have room for molap_height values.
 *
 * Threads: frames may be used from several threads at once for reading; the library initialises itself on first use.
 */
#ifndef MOLAP_H
#define MOLAP_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct molap_frame molap_frame;
typedef struct molap_builder molap_builder;

/* The library */
char *molap_version(void);
const char *molap_last_error(void);
void molap_free(molap_frame *frame);
/* Another handle on the same frame (frames never change), released on its own with molap_free. */
molap_frame *molap_clone(const molap_frame *frame);
void molap_string_free(char *s);
void molap_bytes_free(uint8_t *bytes);

/* Reading: CSV (first line the names of the columns, types inferred), JSON (an array of objects), Parquet */
/* delimiter: ',', '\t', ';'...; 0 for ',' */
molap_frame *molap_read_csv(const char *text, char delimiter);
molap_frame *molap_read_csv_file(const char *path, char delimiter);
molap_frame *molap_read_json(const char *text);
molap_frame *molap_read_parquet(const uint8_t *bytes, int64_t length);
molap_frame *molap_read_parquet_file(const char *path);

/* Building a frame from columns of `rows` values; validity (may be NULL: no null) is 0 where a value is null.
 * molap_builder_finish releases the builder (molap_builder_free one left unfinished). NULL for a negative number of
 * rows; a column with an empty name or the name of a column added before is refused (-1). */
molap_builder *molap_builder_new(int32_t rows);
int32_t molap_builder_add_f64(molap_builder *b, const char *name, const double *values, const uint8_t *validity);
int32_t molap_builder_add_i32(molap_builder *b, const char *name, const int32_t *values, const uint8_t *validity);
int32_t molap_builder_add_i64(molap_builder *b, const char *name, const int64_t *values, const uint8_t *validity);
int32_t molap_builder_add_bool(molap_builder *b, const char *name, const uint8_t *values, const uint8_t *validity);
int32_t molap_builder_add_str(molap_builder *b, const char *name, const char *const *values /* NULL entries: null */);
/* Dates as days since 1970-01-01; date-times (of no time zone) as microseconds since 1970-01-01T00:00. */
int32_t molap_builder_add_date(molap_builder *b, const char *name, const int32_t *values, const uint8_t *validity);
int32_t molap_builder_add_datetime(molap_builder *b, const char *name, const int64_t *values, const uint8_t *validity);
molap_frame *molap_builder_finish(molap_builder *b);
/* Releases a builder that will not be finished. */
void molap_builder_free(molap_builder *b);

/* Shape and columns */
int64_t molap_height(const molap_frame *frame);
int32_t molap_width(const molap_frame *frame);
char *molap_column_name(const molap_frame *frame, int32_t index);
/* "f64", "f32", "i64", "i32", "i16", "i8", "bool", "str", "date", "datetime", "instant", "time", "geometry", "object"... */
char *molap_column_type(const molap_frame *frame, const char *name);

/* The values of a column, converted; a value that is not one of the type asked for (text, 1.5 or 5000000000 as i32) is
 * an error. out (and validity_out, may be NULL) have room for molap_height values.
 * A null is NaN in f64, 0 in the others, and 0 in validity_out. */
int32_t molap_column_f64(const molap_frame *frame, const char *name, double *out, uint8_t *validity_out);
int32_t molap_column_i32(const molap_frame *frame, const char *name, int32_t *out, uint8_t *validity_out);
int32_t molap_column_i64(const molap_frame *frame, const char *name, int64_t *out, uint8_t *validity_out);
int32_t molap_column_bool(const molap_frame *frame, const char *name, uint8_t *out, uint8_t *validity_out);
/* A column of type "date" as days since 1970-01-01; of "datetime", "instant" or "date" as microseconds since
 * 1970-01-01T00:00 (UTC). Text holding ISO dates becomes dates with molap_with_column and TO_DATE(x) or
 * TO_DATETIME(x). */
int32_t molap_column_date(const molap_frame *frame, const char *name, int32_t *out, uint8_t *validity_out);
int32_t molap_column_datetime(const molap_frame *frame, const char *name, int64_t *out, uint8_t *validity_out);
/* The values as UTF-8 text in one buffer (returned, release with molap_string_free): row i from offsets[i] until
 * offsets[i + 1]; offsets has room for molap_height + 1 values. */
char *molap_column_str(const molap_frame *frame, const char *name, int64_t *offsets, uint8_t *validity_out);

/* Rows: a negative number of them is an error */
molap_frame *molap_head(const molap_frame *frame, int64_t n);
molap_frame *molap_tail(const molap_frame *frame, int64_t n);
molap_frame *molap_slice(const molap_frame *frame, int64_t offset, int64_t length);
/* Expressions ("revenue > 10 AND region IN ('North', 'South')", "price * qty"): a row where a part fails or meets a
 * null is null (filter drops it); floats compare as in Kotlin's compareTo, NaN greater than every number and equal to
 * NaN; test with IS_NAN(x), x IS NULL. */
molap_frame *molap_filter(const molap_frame *frame, const char *expression);
/* descending may be NULL (all ascending), else one flag per column */
molap_frame *molap_sort(const molap_frame *frame, const char *const *names, const uint8_t *descending, int32_t count);
molap_frame *molap_unique(const molap_frame *frame, const char *const *names, int32_t count /* 0: all columns */);
molap_frame *molap_drop_nulls(const molap_frame *frame, const char *const *names, int32_t count /* 0: any column */);
/* Fills: a number takes the class of a column of numbers (only a whole number for integers); a value of another
 * kind than the column's (a boolean in a column of numbers, a number in one of text) is refused, NULL returned, unless
 * the column has no value at all. */
molap_frame *molap_fill_null_f64(const molap_frame *frame, const char *name, double value);
molap_frame *molap_fill_null_i64(const molap_frame *frame, const char *name, int64_t value);
molap_frame *molap_fill_null_bool(const molap_frame *frame, const char *name, uint8_t value);
molap_frame *molap_fill_null_date(const molap_frame *frame, const char *name, int32_t epoch_days);
molap_frame *molap_fill_null_datetime(const molap_frame *frame, const char *name, int64_t epoch_micros);
molap_frame *molap_fill_null_str(const molap_frame *frame, const char *name, const char *value);

/* Columns */
molap_frame *molap_select(const molap_frame *frame, const char *const *names, int32_t count);
molap_frame *molap_drop(const molap_frame *frame, const char *const *names, int32_t count);
molap_frame *molap_rename(const molap_frame *frame, const char *from, const char *to);
molap_frame *molap_with_column(const molap_frame *frame, const char *name, const char *expression);

/* Groups: aggregations "sum(price)", "mean(price) as average", "count()", "n_unique(city)", "quantile(price, 0.9)";
 * functions sum, mean, min, max, median, std, var, first, count, n_unique, quantile (q from 0 to 1) and
 * percentile (p from 0 to 100). With key_count 0, one row aggregates the whole frame. */
molap_frame *molap_group_by(const molap_frame *frame, const char *const *keys, int32_t key_count,
                            const char *const *aggregations, int32_t aggregation_count);

/* Joins: how is "inner", "left", "right", "full", "semi" or "anti" (NULL: inner); right_on NULL: the same names as
 * left_on; the columns of other with a name of frame get the suffix (NULL: "_right") */
molap_frame *molap_join(const molap_frame *frame, const molap_frame *other, const char *const *left_on,
                        const char *const *right_on, int32_t count, const char *how, const char *suffix);
molap_frame *molap_concat(const molap_frame *const *frames, int32_t count);

/* Reshaping and statistics: aggregate is "sum", "mean", "min", "max", "first" or "count" (NULL: sum) */
molap_frame *molap_pivot(const molap_frame *frame, const char *const *index, int32_t index_count, const char *columns,
                         const char *values, const char *aggregate);
molap_frame *molap_melt(const molap_frame *frame, const char *const *ids, int32_t id_count, const char *const *values,
                        int32_t value_count /* 0: all others */, const char *variable_name, const char *value_name);
molap_frame *molap_value_counts(const molap_frame *frame, const char *name);
molap_frame *molap_describe(const molap_frame *frame);
/* A copy held in columns: the view computed once */
molap_frame *molap_collect(const molap_frame *frame);

/* Output */
char *molap_to_text(const molap_frame *frame, int32_t max_rows);
char *molap_to_csv(const molap_frame *frame);
char *molap_to_json(const molap_frame *frame);
int32_t molap_write_csv_file(const molap_frame *frame, const char *path);
int32_t molap_write_parquet_file(const molap_frame *frame, const char *path);
uint8_t *molap_to_parquet(const molap_frame *frame, int64_t *length);

/* SQL: SELECT queries (joins, WHERE, GROUP BY, HAVING, ORDER BY, LIMIT, UNION, subqueries in FROM, WITH) translated
 * to MOLAP's operations. molap_sql queries one frame, the table "self":
 *   molap_sql(sales, "SELECT city, SUM(price * quantity) AS revenue FROM self GROUP BY city ORDER BY revenue DESC")
 * A context holds frames under names (each kept alive by the context: the frame may be released after registering it);
 * release it with molap_context_free. An invalid or unsupported query returns NULL, molap_last_error saying why and
 * at which position of the query. */
typedef struct molap_context molap_context;
molap_frame *molap_sql(const molap_frame *frame, const char *query);
molap_context *molap_context_new(void);
void molap_context_free(molap_context *context);
/* 0, or -1 on error; a frame registered under the name before is replaced */
int32_t molap_context_register(molap_context *context, const char *name, const molap_frame *frame);
/* 1 if a frame was registered under the name, 0 if none, -1 on error */
int32_t molap_context_unregister(molap_context *context, const char *name);
/* The names of the frames registered, one per line (release with molap_string_free) */
char *molap_context_tables(const molap_context *context);
molap_frame *molap_context_execute(const molap_context *context, const char *query);

#ifdef __cplusplus
}
#endif

#endif /* MOLAP_H */
