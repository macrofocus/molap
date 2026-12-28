/*
 * molap_nif.c: the NIF of MOLAP for Elixir, over the C library libmolap (molap.h).
 *
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * A frame is a resource holding a molap_frame handle, released with molap_free when the resource is collected. Every
 * function returns {:ok, value} or {:error, message}; those that compute over the rows run on the dirty CPU schedulers.
 * Binaries from Elixir are copied into NUL-terminated strings for the library, kept in an arena released at the end of
 * each call. A SQL context is a resource holding a molap_context, released with molap_context_free when collected; a
 * read-write lock lets several processes query it at once while registering waits for them.
 */
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <erl_nif.h>
#include "molap.h"

static ErlNifResourceType *FRAME, *CONTEXT;

typedef struct {
    molap_frame *frame;
} frame_res;

typedef struct {
    molap_context *context;
    ErlNifRWLock *lock;
} context_res;

static ERL_NIF_TERM atom_ok, atom_error, atom_nil, atom_true, atom_false, atom_nan, atom_infinity, atom_neg_infinity;
static ERL_NIF_TERM atom_f64, atom_i32, atom_i64, atom_bool, atom_str, atom_date, atom_datetime, atom_instant;

static void frame_dtor(ErlNifEnv *env, void *obj) {
    frame_res *r = (frame_res *) obj;
    if (r->frame) molap_free(r->frame);
    r->frame = NULL;
}

static void context_dtor(ErlNifEnv *env, void *obj) {
    context_res *r = (context_res *) obj;
    if (r->context) molap_context_free(r->context);
    r->context = NULL;
    if (r->lock) enif_rwlock_destroy(r->lock);
    r->lock = NULL;
}

/* ---- arena of the strings of one call ------------------------------------------------------------------------- */

#define ARENA_MAX 256

typedef struct {
    void *items[ARENA_MAX];
    int count;
} arena;

static void *arena_alloc(arena *a, size_t size) {
    if (a->count >= ARENA_MAX) return NULL;
    void *p = enif_alloc(size ? size : 1);
    if (p) a->items[a->count++] = p;
    return p;
}

static void arena_free(arena *a) {
    for (int i = 0; i < a->count; i++) enif_free(a->items[i]);
    a->count = 0;
}

/* ---- terms ---------------------------------------------------------------------------------------------------- */

static ERL_NIF_TERM make_string(ErlNifEnv *env, const char *s, size_t length) {
    ERL_NIF_TERM term;
    unsigned char *data = enif_make_new_binary(env, length, &term);
    if (length) memcpy(data, s, length);
    return term;
}

static ERL_NIF_TERM error_message(ErlNifEnv *env, const char *message) {
    if (!message) message = "unknown error in MOLAP";
    return enif_make_tuple2(env, atom_error, make_string(env, message, strlen(message)));
}

static ERL_NIF_TERM last_error(ErlNifEnv *env) { return error_message(env, molap_last_error()); }

static ERL_NIF_TERM ok(ErlNifEnv *env, ERL_NIF_TERM value) { return enif_make_tuple2(env, atom_ok, value); }

/* {:ok, resource} of a frame returned by the library, or {:error, message} if NULL */
static ERL_NIF_TERM frame_result(ErlNifEnv *env, molap_frame *frame) {
    if (!frame) return last_error(env);
    frame_res *r = enif_alloc_resource(FRAME, sizeof(frame_res));
    if (!r) {
        molap_free(frame);
        return error_message(env, "out of memory");
    }
    r->frame = frame;
    ERL_NIF_TERM term = enif_make_resource(env, r);
    enif_release_resource(r);
    return ok(env, term);
}

/* the text returned by the library as a binary, released */
static ERL_NIF_TERM string_result(ErlNifEnv *env, char *s) {
    if (!s) return last_error(env);
    ERL_NIF_TERM term = make_string(env, s, strlen(s));
    molap_string_free(s);
    return ok(env, term);
}

static ERL_NIF_TERM status_result(ErlNifEnv *env, int32_t status) {
    return status == 0 ? atom_ok : last_error(env);
}

static int get_frame(ErlNifEnv *env, ERL_NIF_TERM term, molap_frame **out) {
    frame_res *r;
    if (!enif_get_resource(env, term, FRAME, (void **) &r) || !r->frame) return 0;
    *out = r->frame;
    return 1;
}

/* a binary (or iolist) as a NUL-terminated string of the arena; nil gives NULL when nullable */
static int get_cstr(ErlNifEnv *env, ERL_NIF_TERM term, arena *a, const char **out, int nullable) {
    if (nullable && enif_is_identical(term, atom_nil)) {
        *out = NULL;
        return 1;
    }
    ErlNifBinary bin;
    if (!enif_inspect_iolist_as_binary(env, term, &bin)) return 0;
    char *s = arena_alloc(a, bin.size + 1);
    if (!s) return 0;
    memcpy(s, bin.data, bin.size);
    s[bin.size] = 0;
    *out = s;
    return 1;
}

/* a list of binaries as an array of strings of the arena */
static int get_cstr_list(ErlNifEnv *env, ERL_NIF_TERM list, arena *a, const char ***out, int32_t *count) {
    unsigned length;
    if (!enif_get_list_length(env, list, &length)) return 0;
    const char **items = arena_alloc(a, sizeof(char *) * (length ? length : 1));
    if (!items) return 0;
    ERL_NIF_TERM head, tail = list;
    for (unsigned i = 0; i < length; i++) {
        enif_get_list_cell(env, tail, &head, &tail);
        if (!get_cstr(env, head, a, &items[i], 0)) return 0;
    }
    *out = items;
    *count = (int32_t) length;
    return 1;
}

#define BADARG(a) do { arena_free(a); return enif_make_badarg(env); } while (0)

/* ---- the library ---------------------------------------------------------------------------------------------- */

static ERL_NIF_TERM nif_version(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    return string_result(env, molap_version());
}

/* ---- reading -------------------------------------------------------------------------------------------------- */

static ERL_NIF_TERM nif_read_csv(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    const char *text;
    int delimiter;
    if (!get_cstr(env, argv[0], &a, &text, 0) || !enif_get_int(env, argv[1], &delimiter)) BADARG(&a);
    molap_frame *f = molap_read_csv(text, (char) delimiter);
    arena_free(&a);
    return frame_result(env, f);
}

static ERL_NIF_TERM nif_read_csv_file(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    const char *path;
    int delimiter;
    if (!get_cstr(env, argv[0], &a, &path, 0) || !enif_get_int(env, argv[1], &delimiter)) BADARG(&a);
    molap_frame *f = molap_read_csv_file(path, (char) delimiter);
    arena_free(&a);
    return frame_result(env, f);
}

static ERL_NIF_TERM nif_read_json(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    const char *text;
    if (!get_cstr(env, argv[0], &a, &text, 0)) BADARG(&a);
    molap_frame *f = molap_read_json(text);
    arena_free(&a);
    return frame_result(env, f);
}

static ERL_NIF_TERM nif_read_parquet(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    ErlNifBinary bin;
    if (!enif_inspect_binary(env, argv[0], &bin)) return enif_make_badarg(env);
    return frame_result(env, molap_read_parquet(bin.data, (int64_t) bin.size));
}

static ERL_NIF_TERM nif_read_parquet_file(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    const char *path;
    if (!get_cstr(env, argv[0], &a, &path, 0)) BADARG(&a);
    molap_frame *f = molap_read_parquet_file(path);
    arena_free(&a);
    return frame_result(env, f);
}

/* ---- building: from_columns(rows, [{name, type, values}]) ------------------------------------------------------ */

static int is_number(ErlNifEnv *env, ERL_NIF_TERM t, double *d) {
    ErlNifSInt64 i;
    if (enif_get_double(env, t, d)) return 1;
    if (enif_get_int64(env, t, &i)) {
        *d = (double) i;
        return 1;
    }
    if (enif_is_identical(t, atom_nan)) { *d = NAN; return 1; }
    if (enif_is_identical(t, atom_infinity)) { *d = INFINITY; return 1; }
    if (enif_is_identical(t, atom_neg_infinity)) { *d = -INFINITY; return 1; }
    return 0;
}

static int add_column(ErlNifEnv *env, molap_builder *b, ERL_NIF_TERM spec, unsigned rows, const char **error) {
    int arity;
    const ERL_NIF_TERM *tuple;
    ErlNifBinary name_bin;
    if (!enif_get_tuple(env, spec, &arity, &tuple) || arity != 3 || !enif_inspect_iolist_as_binary(env, tuple[0], &name_bin)) {
        *error = "a column is {name, type, values}";
        return 0;
    }
    char *name = enif_alloc(name_bin.size + 1);
    memcpy(name, name_bin.data, name_bin.size);
    name[name_bin.size] = 0;
    ERL_NIF_TERM type = tuple[1], list = tuple[2], head;
    unsigned length;
    int okay = 0;
    if (!enif_get_list_length(env, list, &length) || length != rows) {
        *error = "the columns must be lists of the same length";
        enif_free(name);
        return 0;
    }
    uint8_t *valid = enif_alloc(rows ? rows : 1);
    int has_null = 0;
    if (enif_is_identical(type, atom_str)) {
        const char **values = enif_alloc(sizeof(char *) * (rows ? rows : 1));
        char **owned = enif_alloc(sizeof(char *) * (rows ? rows : 1));
        unsigned made = 0;
        okay = 1;
        for (unsigned i = 0; i < rows; i++) {
            ErlNifBinary bin;
            enif_get_list_cell(env, list, &head, &list);
            if (enif_is_identical(head, atom_nil)) {
                values[i] = NULL;
            } else if (enif_inspect_iolist_as_binary(env, head, &bin)) {
                char *s = enif_alloc(bin.size + 1);
                memcpy(s, bin.data, bin.size);
                s[bin.size] = 0;
                owned[made++] = s;
                values[i] = s;
            } else {
                *error = "a value of a string column is not a string";
                okay = 0;
                break;
            }
        }
        if (okay && molap_builder_add_str(b, name, values) != 0) {
            *error = molap_last_error();
            okay = 0;
        }
        for (unsigned i = 0; i < made; i++) enif_free(owned[i]);
        enif_free(owned);
        enif_free(values);
    } else if (enif_is_identical(type, atom_f64)) {
        double *values = enif_alloc(sizeof(double) * (rows ? rows : 1));
        okay = 1;
        for (unsigned i = 0; i < rows; i++) {
            enif_get_list_cell(env, list, &head, &list);
            valid[i] = 1;
            if (enif_is_identical(head, atom_nil)) {
                values[i] = NAN;
                valid[i] = 0;
                has_null = 1;
            } else if (!is_number(env, head, &values[i])) {
                *error = "a value of a float column is not a number";
                okay = 0;
                break;
            }
        }
        if (okay && molap_builder_add_f64(b, name, values, has_null ? valid : NULL) != 0) {
            *error = molap_last_error();
            okay = 0;
        }
        enif_free(values);
    } else if (enif_is_identical(type, atom_i32) || enif_is_identical(type, atom_i64) ||
               enif_is_identical(type, atom_date) || enif_is_identical(type, atom_datetime)) {
        /* dates as days since 1970-01-01 (32 bits), date-times as microseconds since 1970-01-01T00:00 */
        int date = enif_is_identical(type, atom_date), datetime = enif_is_identical(type, atom_datetime);
        int wide = enif_is_identical(type, atom_i64) || datetime;
        int64_t *values = enif_alloc(sizeof(int64_t) * (rows ? rows : 1));
        okay = 1;
        for (unsigned i = 0; i < rows; i++) {
            ErlNifSInt64 v;
            enif_get_list_cell(env, list, &head, &list);
            valid[i] = 1;
            if (enif_is_identical(head, atom_nil)) {
                values[i] = 0;
                valid[i] = 0;
                has_null = 1;
            } else if (enif_get_int64(env, head, &v) && (wide || (v >= INT32_MIN && v <= INT32_MAX))) {
                values[i] = v;
            } else {
                *error = datetime ? "a value of a datetime column is not a date-time"
                         : date   ? "a value of a date column is not a date"
                         : wide   ? "a value of an integer column is not a 64-bit integer"
                                  : "a value of an i32 column is not a 32-bit integer";
                okay = 0;
                break;
            }
        }
        if (okay) {
            int32_t status;
            if (datetime) {
                status = molap_builder_add_datetime(b, name, values, has_null ? valid : NULL);
            } else if (wide) {
                status = molap_builder_add_i64(b, name, values, has_null ? valid : NULL);
            } else {
                int32_t *narrow = enif_alloc(sizeof(int32_t) * (rows ? rows : 1));
                for (unsigned i = 0; i < rows; i++) narrow[i] = (int32_t) values[i];
                status = date ? molap_builder_add_date(b, name, narrow, has_null ? valid : NULL)
                              : molap_builder_add_i32(b, name, narrow, has_null ? valid : NULL);
                enif_free(narrow);
            }
            if (status != 0) {
                *error = molap_last_error();
                okay = 0;
            }
        }
        enif_free(values);
    } else if (enif_is_identical(type, atom_bool)) {
        uint8_t *values = enif_alloc(rows ? rows : 1);
        okay = 1;
        for (unsigned i = 0; i < rows; i++) {
            enif_get_list_cell(env, list, &head, &list);
            valid[i] = 1;
            if (enif_is_identical(head, atom_nil)) {
                values[i] = 0;
                valid[i] = 0;
                has_null = 1;
            } else if (enif_is_identical(head, atom_true) || enif_is_identical(head, atom_false)) {
                values[i] = enif_is_identical(head, atom_true);
            } else {
                *error = "a value of a boolean column is not a boolean";
                okay = 0;
                break;
            }
        }
        if (okay && molap_builder_add_bool(b, name, values, has_null ? valid : NULL) != 0) {
            *error = molap_last_error();
            okay = 0;
        }
        enif_free(values);
    } else {
        *error = "the type of a column is :f64, :i32, :i64, :bool, :str, :date or :datetime";
    }
    enif_free(valid);
    enif_free(name);
    return okay;
}

static ERL_NIF_TERM nif_from_columns(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    unsigned rows;
    ERL_NIF_TERM list = argv[1], head;
    if (!enif_get_uint(env, argv[0], &rows) || !enif_is_list(env, list)) return enif_make_badarg(env);
    molap_builder *b = molap_builder_new((int32_t) rows);
    if (!b) return last_error(env);
    while (enif_get_list_cell(env, list, &head, &list)) {
        const char *error = NULL;
        if (!add_column(env, b, head, rows, &error)) {
            ERL_NIF_TERM result = error_message(env, error); /* the message copied before the builder is released */
            molap_builder_free(b);
            return result;
        }
    }
    return frame_result(env, molap_builder_finish(b));
}

/* ---- shape and columns ---------------------------------------------------------------------------------------- */

static ERL_NIF_TERM nif_height(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    if (!get_frame(env, argv[0], &f)) return enif_make_badarg(env);
    int64_t h = molap_height(f);
    return h < 0 ? last_error(env) : ok(env, enif_make_int64(env, h));
}

static ERL_NIF_TERM nif_width(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    if (!get_frame(env, argv[0], &f)) return enif_make_badarg(env);
    int32_t w = molap_width(f);
    return w < 0 ? last_error(env) : ok(env, enif_make_int(env, w));
}

/* the names of the columns, or their types with types = true */
static ERL_NIF_TERM nif_columns(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    if (!get_frame(env, argv[0], &f)) return enif_make_badarg(env);
    int types = enif_is_identical(argv[1], atom_true);
    int32_t w = molap_width(f);
    if (w < 0) return last_error(env);
    ERL_NIF_TERM list = enif_make_list(env, 0);
    for (int32_t i = w - 1; i >= 0; i--) {
        char *name = molap_column_name(f, i);
        if (!name) return last_error(env);
        ERL_NIF_TERM item;
        if (types) {
            char *type = molap_column_type(f, name);
            molap_string_free(name);
            if (!type) return last_error(env);
            item = make_string(env, type, strlen(type));
            molap_string_free(type);
        } else {
            item = make_string(env, name, strlen(name));
            molap_string_free(name);
        }
        list = enif_make_list_cell(env, item, list);
    }
    return ok(env, list);
}

static ERL_NIF_TERM float_term(ErlNifEnv *env, double v) {
    if (isnan(v)) return atom_nan;
    if (isinf(v)) return v > 0 ? atom_infinity : atom_neg_infinity;
    return enif_make_double(env, v);
}

/* the values of a column as a list, after its type: floats (:nan, :infinity), integers, booleans, binaries; nil for null.
 * A column of dates gives {:date, days since 1970-01-01}, of date-times {:datetime, microseconds} and of instants
 * {:instant, microseconds since 1970-01-01T00:00Z}, the lists of integers made Date, NaiveDateTime, DateTime by Molap. */
static ERL_NIF_TERM nif_column(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    molap_frame *f;
    const char *name;
    if (!get_frame(env, argv[0], &f) || !get_cstr(env, argv[1], &a, &name, 0)) BADARG(&a);
    char *type = molap_column_type(f, name);
    if (!type) {
        arena_free(&a);
        return last_error(env);
    }
    int64_t n = molap_height(f);
    ERL_NIF_TERM *items = enif_alloc(sizeof(ERL_NIF_TERM) * (n ? n : 1));
    uint8_t *valid = enif_alloc(n ? n : 1);
    int32_t status = 0;
    ERL_NIF_TERM tag = 0;
    if (!strcmp(type, "f64") || !strcmp(type, "f32")) {
        double *v = enif_alloc(sizeof(double) * (n ? n : 1));
        status = molap_column_f64(f, name, v, valid);
        if (status == 0) for (int64_t i = 0; i < n; i++) items[i] = valid[i] ? float_term(env, v[i]) : atom_nil;
        enif_free(v);
    } else if (!strcmp(type, "i32") || !strcmp(type, "i16") || !strcmp(type, "i8")) {
        int32_t *v = enif_alloc(sizeof(int32_t) * (n ? n : 1));
        status = molap_column_i32(f, name, v, valid);
        if (status == 0) for (int64_t i = 0; i < n; i++) items[i] = valid[i] ? enif_make_int(env, v[i]) : atom_nil;
        enif_free(v);
    } else if (!strcmp(type, "i64")) {
        int64_t *v = enif_alloc(sizeof(int64_t) * (n ? n : 1));
        status = molap_column_i64(f, name, v, valid);
        if (status == 0) for (int64_t i = 0; i < n; i++) items[i] = valid[i] ? enif_make_int64(env, v[i]) : atom_nil;
        enif_free(v);
    } else if (!strcmp(type, "date")) {
        int32_t *v = enif_alloc(sizeof(int32_t) * (n ? n : 1));
        status = molap_column_date(f, name, v, valid);
        if (status == 0) for (int64_t i = 0; i < n; i++) items[i] = valid[i] ? enif_make_int(env, v[i]) : atom_nil;
        enif_free(v);
        tag = atom_date;
    } else if (!strcmp(type, "datetime") || !strcmp(type, "instant")) {
        int64_t *v = enif_alloc(sizeof(int64_t) * (n ? n : 1));
        status = molap_column_datetime(f, name, v, valid);
        if (status == 0) for (int64_t i = 0; i < n; i++) items[i] = valid[i] ? enif_make_int64(env, v[i]) : atom_nil;
        enif_free(v);
        tag = !strcmp(type, "instant") ? atom_instant : atom_datetime;
    } else if (!strcmp(type, "bool")) {
        uint8_t *v = enif_alloc(n ? n : 1);
        status = molap_column_bool(f, name, v, valid);
        if (status == 0) for (int64_t i = 0; i < n; i++) items[i] = valid[i] ? (v[i] ? atom_true : atom_false) : atom_nil;
        enif_free(v);
    } else {
        int64_t *offsets = enif_alloc(sizeof(int64_t) * (n + 1));
        char *text = molap_column_str(f, name, offsets, valid);
        if (!text) {
            status = -1;
        } else {
            for (int64_t i = 0; i < n; i++)
                items[i] = valid[i] ? make_string(env, text + offsets[i], (size_t) (offsets[i + 1] - offsets[i])) : atom_nil;
            molap_string_free(text);
        }
        enif_free(offsets);
    }
    molap_string_free(type);
    ERL_NIF_TERM result = last_error(env);
    if (status == 0) {
        ERL_NIF_TERM list = enif_make_list_from_array(env, items, (unsigned) n);
        result = ok(env, tag ? enif_make_tuple2(env, tag, list) : list);
    }
    enif_free(items);
    enif_free(valid);
    arena_free(&a);
    return result;
}

/* ---- rows ----------------------------------------------------------------------------------------------------- */

static ERL_NIF_TERM nif_head(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    ErlNifSInt64 n;
    if (!get_frame(env, argv[0], &f) || !enif_get_int64(env, argv[1], &n)) return enif_make_badarg(env);
    return frame_result(env, molap_head(f, n));
}

static ERL_NIF_TERM nif_tail(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    ErlNifSInt64 n;
    if (!get_frame(env, argv[0], &f) || !enif_get_int64(env, argv[1], &n)) return enif_make_badarg(env);
    return frame_result(env, molap_tail(f, n));
}

static ERL_NIF_TERM nif_slice(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    ErlNifSInt64 offset, length;
    if (!get_frame(env, argv[0], &f) || !enif_get_int64(env, argv[1], &offset) || !enif_get_int64(env, argv[2], &length))
        return enif_make_badarg(env);
    return frame_result(env, molap_slice(f, offset, length));
}

static ERL_NIF_TERM nif_filter(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    molap_frame *f;
    const char *expression;
    if (!get_frame(env, argv[0], &f) || !get_cstr(env, argv[1], &a, &expression, 0)) BADARG(&a);
    molap_frame *r = molap_filter(f, expression);
    arena_free(&a);
    return frame_result(env, r);
}

/* sort(frame, names, descending: list of booleans) */
static ERL_NIF_TERM nif_sort(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    molap_frame *f;
    const char **names;
    int32_t count;
    unsigned flags;
    if (!get_frame(env, argv[0], &f) || !get_cstr_list(env, argv[1], &a, &names, &count) ||
        !enif_get_list_length(env, argv[2], &flags) || (int32_t) flags != count)
        BADARG(&a);
    uint8_t *descending = arena_alloc(&a, count ? count : 1);
    ERL_NIF_TERM head, tail = argv[2];
    for (int32_t i = 0; i < count; i++) {
        enif_get_list_cell(env, tail, &head, &tail);
        descending[i] = enif_is_identical(head, atom_true);
    }
    molap_frame *r = molap_sort(f, names, descending, count);
    arena_free(&a);
    return frame_result(env, r);
}

typedef molap_frame *(*names_op)(const molap_frame *, const char *const *, int32_t);

static ERL_NIF_TERM names_call(ErlNifEnv *env, const ERL_NIF_TERM argv[], names_op op) {
    arena a = {0};
    molap_frame *f;
    const char **names;
    int32_t count;
    if (!get_frame(env, argv[0], &f) || !get_cstr_list(env, argv[1], &a, &names, &count)) BADARG(&a);
    molap_frame *r = op(f, names, count);
    arena_free(&a);
    return frame_result(env, r);
}

static ERL_NIF_TERM nif_unique(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) { return names_call(env, argv, molap_unique); }
static ERL_NIF_TERM nif_drop_nulls(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) { return names_call(env, argv, molap_drop_nulls); }
static ERL_NIF_TERM nif_select(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) { return names_call(env, argv, molap_select); }
static ERL_NIF_TERM nif_drop(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) { return names_call(env, argv, molap_drop); }

/* fill_null(frame, name, value): a boolean, an integer, a float (or :nan, :infinity), or a binary; the library converts
 * the value to the class of the column, refusing one that does not fit (2.5 into a column of integers) */
static ERL_NIF_TERM nif_fill_null(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    molap_frame *f, *r;
    const char *name, *text;
    double number;
    ErlNifSInt64 integer;
    if (!get_frame(env, argv[0], &f) || !get_cstr(env, argv[1], &a, &name, 0)) BADARG(&a);
    if (enif_is_identical(argv[2], atom_true) || enif_is_identical(argv[2], atom_false))
        r = molap_fill_null_bool(f, name, enif_is_identical(argv[2], atom_true));
    else if (enif_get_int64(env, argv[2], &integer)) r = molap_fill_null_i64(f, name, integer);
    else if (is_number(env, argv[2], &number)) r = molap_fill_null_f64(f, name, number);
    else if (get_cstr(env, argv[2], &a, &text, 0)) r = molap_fill_null_str(f, name, text);
    else BADARG(&a);
    arena_free(&a);
    return frame_result(env, r);
}

/* ---- columns -------------------------------------------------------------------------------------------------- */

typedef molap_frame *(*two_strings_op)(const molap_frame *, const char *, const char *);

static ERL_NIF_TERM two_strings_call(ErlNifEnv *env, const ERL_NIF_TERM argv[], two_strings_op op) {
    arena a = {0};
    molap_frame *f;
    const char *x, *y;
    if (!get_frame(env, argv[0], &f) || !get_cstr(env, argv[1], &a, &x, 0) || !get_cstr(env, argv[2], &a, &y, 0)) BADARG(&a);
    molap_frame *r = op(f, x, y);
    arena_free(&a);
    return frame_result(env, r);
}

static ERL_NIF_TERM nif_rename(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) { return two_strings_call(env, argv, molap_rename); }
static ERL_NIF_TERM nif_with_column(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) { return two_strings_call(env, argv, molap_with_column); }

/* ---- groups, joins, reshaping, statistics --------------------------------------------------------------------- */

static ERL_NIF_TERM nif_group_by(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    molap_frame *f;
    const char **keys, **aggregations;
    int32_t key_count, aggregation_count;
    if (!get_frame(env, argv[0], &f) || !get_cstr_list(env, argv[1], &a, &keys, &key_count) ||
        !get_cstr_list(env, argv[2], &a, &aggregations, &aggregation_count))
        BADARG(&a);
    molap_frame *r = molap_group_by(f, keys, key_count, aggregations, aggregation_count);
    arena_free(&a);
    return frame_result(env, r);
}

/* join(frame, other, left_on, right_on | nil, how, suffix) */
static ERL_NIF_TERM nif_join(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    molap_frame *f, *other;
    const char **left_on, **right_on = NULL, *how, *suffix;
    int32_t count, right_count;
    if (!get_frame(env, argv[0], &f) || !get_frame(env, argv[1], &other) || !get_cstr_list(env, argv[2], &a, &left_on, &count) ||
        !get_cstr(env, argv[4], &a, &how, 1) || !get_cstr(env, argv[5], &a, &suffix, 1))
        BADARG(&a);
    if (!enif_is_identical(argv[3], atom_nil)) {
        if (!get_cstr_list(env, argv[3], &a, &right_on, &right_count) || right_count != count) BADARG(&a);
    }
    molap_frame *r = molap_join(f, other, left_on, right_on, count, how, suffix);
    arena_free(&a);
    return frame_result(env, r);
}

static ERL_NIF_TERM nif_concat(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    unsigned length;
    if (!enif_get_list_length(env, argv[0], &length) || length == 0) return enif_make_badarg(env);
    const molap_frame **frames = enif_alloc(sizeof(molap_frame *) * length);
    ERL_NIF_TERM head, tail = argv[0];
    for (unsigned i = 0; i < length; i++) {
        molap_frame *f;
        enif_get_list_cell(env, tail, &head, &tail);
        if (!get_frame(env, head, &f)) {
            enif_free(frames);
            return enif_make_badarg(env);
        }
        frames[i] = f;
    }
    molap_frame *r = molap_concat(frames, (int32_t) length);
    enif_free(frames);
    return frame_result(env, r);
}

/* pivot(frame, index, columns, values, aggregate | nil) */
static ERL_NIF_TERM nif_pivot(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    molap_frame *f;
    const char **index, *columns, *values, *aggregate;
    int32_t index_count;
    if (!get_frame(env, argv[0], &f) || !get_cstr_list(env, argv[1], &a, &index, &index_count) ||
        !get_cstr(env, argv[2], &a, &columns, 0) || !get_cstr(env, argv[3], &a, &values, 0) || !get_cstr(env, argv[4], &a, &aggregate, 1))
        BADARG(&a);
    molap_frame *r = molap_pivot(f, index, index_count, columns, values, aggregate);
    arena_free(&a);
    return frame_result(env, r);
}

/* melt(frame, ids, values, variable_name, value_name) */
static ERL_NIF_TERM nif_melt(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    molap_frame *f;
    const char **ids, **values, *variable_name, *value_name;
    int32_t id_count, value_count;
    if (!get_frame(env, argv[0], &f) || !get_cstr_list(env, argv[1], &a, &ids, &id_count) ||
        !get_cstr_list(env, argv[2], &a, &values, &value_count) || !get_cstr(env, argv[3], &a, &variable_name, 0) ||
        !get_cstr(env, argv[4], &a, &value_name, 0))
        BADARG(&a);
    molap_frame *r = molap_melt(f, ids, id_count, values, value_count, variable_name, value_name);
    arena_free(&a);
    return frame_result(env, r);
}

static ERL_NIF_TERM nif_value_counts(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    molap_frame *f;
    const char *name;
    if (!get_frame(env, argv[0], &f) || !get_cstr(env, argv[1], &a, &name, 0)) BADARG(&a);
    molap_frame *r = molap_value_counts(f, name);
    arena_free(&a);
    return frame_result(env, r);
}

static ERL_NIF_TERM nif_describe(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    if (!get_frame(env, argv[0], &f)) return enif_make_badarg(env);
    return frame_result(env, molap_describe(f));
}

static ERL_NIF_TERM nif_collect(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    if (!get_frame(env, argv[0], &f)) return enif_make_badarg(env);
    return frame_result(env, molap_collect(f));
}

/* ---- SQL ------------------------------------------------------------------------------------------------------ */

static ERL_NIF_TERM nif_sql(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    molap_frame *f;
    const char *query;
    if (!get_frame(env, argv[0], &f) || !get_cstr(env, argv[1], &a, &query, 0)) BADARG(&a);
    molap_frame *r = molap_sql(f, query);
    arena_free(&a);
    return frame_result(env, r);
}

static int get_context(ErlNifEnv *env, ERL_NIF_TERM term, context_res **out) {
    context_res *r;
    if (!enif_get_resource(env, term, CONTEXT, (void **) &r) || !r->context) return 0;
    *out = r;
    return 1;
}

static ERL_NIF_TERM nif_context_new(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_context *c = molap_context_new();
    if (!c) return last_error(env);
    context_res *r = enif_alloc_resource(CONTEXT, sizeof(context_res));
    if (!r) {
        molap_context_free(c);
        return error_message(env, "out of memory");
    }
    r->context = c;
    r->lock = enif_rwlock_create("molap_context");
    ERL_NIF_TERM term = enif_make_resource(env, r);
    enif_release_resource(r);
    if (!r->lock) return error_message(env, "out of memory");
    return ok(env, term);
}

/* register(context, name, frame): :ok, the context keeping the frame */
static ERL_NIF_TERM nif_context_register(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    context_res *c;
    molap_frame *f;
    const char *name;
    if (!get_context(env, argv[0], &c) || !get_cstr(env, argv[1], &a, &name, 0) || !get_frame(env, argv[2], &f)) BADARG(&a);
    enif_rwlock_rwlock(c->lock);
    int32_t status = molap_context_register(c->context, name, f);
    ERL_NIF_TERM result = status == 0 ? atom_ok : last_error(env);
    enif_rwlock_rwunlock(c->lock);
    arena_free(&a);
    return result;
}

/* unregister(context, name): {:ok, true} if a frame was registered under the name, {:ok, false} if none */
static ERL_NIF_TERM nif_context_unregister(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    context_res *c;
    const char *name;
    if (!get_context(env, argv[0], &c) || !get_cstr(env, argv[1], &a, &name, 0)) BADARG(&a);
    enif_rwlock_rwlock(c->lock);
    int32_t status = molap_context_unregister(c->context, name);
    ERL_NIF_TERM result = status < 0 ? last_error(env) : ok(env, status == 1 ? atom_true : atom_false);
    enif_rwlock_rwunlock(c->lock);
    arena_free(&a);
    return result;
}

/* tables(context): {:ok, names}, in the order registered */
static ERL_NIF_TERM nif_context_tables(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    context_res *c;
    if (!get_context(env, argv[0], &c)) return enif_make_badarg(env);
    enif_rwlock_rlock(c->lock);
    char *text = molap_context_tables(c->context);
    ERL_NIF_TERM result = last_error(env);
    if (text) {
        ERL_NIF_TERM list = enif_make_list(env, 0);
        size_t length = strlen(text), end = length;
        if (length > 0) {
            for (size_t i = length + 1; i-- > 0;) {
                if (i == 0 || text[i - 1] == '\n') {
                    list = enif_make_list_cell(env, make_string(env, text + i, end - i), list);
                    end = i ? i - 1 : 0;
                }
            }
        }
        molap_string_free(text);
        result = ok(env, list);
    }
    enif_rwlock_runlock(c->lock);
    return result;
}

static ERL_NIF_TERM nif_context_execute(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    arena a = {0};
    context_res *c;
    const char *query;
    if (!get_context(env, argv[0], &c) || !get_cstr(env, argv[1], &a, &query, 0)) BADARG(&a);
    enif_rwlock_rlock(c->lock);
    molap_frame *r = molap_context_execute(c->context, query);
    ERL_NIF_TERM result = frame_result(env, r); /* the error read on this thread, before another call */
    enif_rwlock_runlock(c->lock);
    arena_free(&a);
    return result;
}

/* ---- output --------------------------------------------------------------------------------------------------- */

static ERL_NIF_TERM nif_to_text(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    int max_rows;
    if (!get_frame(env, argv[0], &f) || !enif_get_int(env, argv[1], &max_rows)) return enif_make_badarg(env);
    return string_result(env, molap_to_text(f, max_rows));
}

static ERL_NIF_TERM nif_to_csv(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    if (!get_frame(env, argv[0], &f)) return enif_make_badarg(env);
    return string_result(env, molap_to_csv(f));
}

static ERL_NIF_TERM nif_to_json(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    if (!get_frame(env, argv[0], &f)) return enif_make_badarg(env);
    return string_result(env, molap_to_json(f));
}

static ERL_NIF_TERM nif_to_parquet(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) {
    molap_frame *f;
    int64_t length = 0;
    if (!get_frame(env, argv[0], &f)) return enif_make_badarg(env);
    uint8_t *bytes = molap_to_parquet(f, &length);
    if (!bytes) return last_error(env);
    ERL_NIF_TERM term = make_string(env, (const char *) bytes, (size_t) length);
    molap_bytes_free(bytes);
    return ok(env, term);
}

typedef int32_t (*write_op)(const molap_frame *, const char *);

static ERL_NIF_TERM write_call(ErlNifEnv *env, const ERL_NIF_TERM argv[], write_op op) {
    arena a = {0};
    molap_frame *f;
    const char *path;
    if (!get_frame(env, argv[0], &f) || !get_cstr(env, argv[1], &a, &path, 0)) BADARG(&a);
    int32_t status = op(f, path);
    arena_free(&a);
    return status_result(env, status);
}

static ERL_NIF_TERM nif_write_csv(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) { return write_call(env, argv, molap_write_csv_file); }
static ERL_NIF_TERM nif_write_parquet(ErlNifEnv *env, int argc, const ERL_NIF_TERM argv[]) { return write_call(env, argv, molap_write_parquet_file); }

/* ---- loading -------------------------------------------------------------------------------------------------- */

static int load(ErlNifEnv *env, void **priv, ERL_NIF_TERM info) {
    FRAME = enif_open_resource_type(env, NULL, "molap_frame", frame_dtor, ERL_NIF_RT_CREATE | ERL_NIF_RT_TAKEOVER, NULL);
    if (!FRAME) return 1;
    CONTEXT = enif_open_resource_type(env, NULL, "molap_context", context_dtor, ERL_NIF_RT_CREATE | ERL_NIF_RT_TAKEOVER, NULL);
    if (!CONTEXT) return 1;
    atom_ok = enif_make_atom(env, "ok");
    atom_error = enif_make_atom(env, "error");
    atom_nil = enif_make_atom(env, "nil");
    atom_true = enif_make_atom(env, "true");
    atom_false = enif_make_atom(env, "false");
    atom_nan = enif_make_atom(env, "nan");
    atom_infinity = enif_make_atom(env, "infinity");
    atom_neg_infinity = enif_make_atom(env, "neg_infinity");
    atom_f64 = enif_make_atom(env, "f64");
    atom_i32 = enif_make_atom(env, "i32");
    atom_i64 = enif_make_atom(env, "i64");
    atom_bool = enif_make_atom(env, "bool");
    atom_str = enif_make_atom(env, "str");
    atom_date = enif_make_atom(env, "date");
    atom_datetime = enif_make_atom(env, "datetime");
    atom_instant = enif_make_atom(env, "instant");
    return 0;
}

static int upgrade(ErlNifEnv *env, void **priv, void **old_priv, ERL_NIF_TERM info) { return load(env, priv, info); }

#define DIRTY ERL_NIF_DIRTY_JOB_CPU_BOUND

static ErlNifFunc functions[] = {
    {"version", 0, nif_version, 0},
    {"read_csv", 2, nif_read_csv, DIRTY},
    {"read_csv_file", 2, nif_read_csv_file, DIRTY},
    {"read_json", 1, nif_read_json, DIRTY},
    {"read_parquet", 1, nif_read_parquet, DIRTY},
    {"read_parquet_file", 1, nif_read_parquet_file, DIRTY},
    {"from_columns", 2, nif_from_columns, DIRTY},
    {"height", 1, nif_height, DIRTY},
    {"width", 1, nif_width, 0},
    {"columns", 2, nif_columns, 0},
    {"column", 2, nif_column, DIRTY},
    {"head", 2, nif_head, DIRTY},
    {"tail", 2, nif_tail, DIRTY},
    {"slice", 3, nif_slice, DIRTY},
    {"filter", 2, nif_filter, DIRTY},
    {"sort", 3, nif_sort, DIRTY},
    {"unique", 2, nif_unique, DIRTY},
    {"drop_nulls", 2, nif_drop_nulls, DIRTY},
    {"fill_null", 3, nif_fill_null, DIRTY},
    {"select", 2, nif_select, 0},
    {"drop", 2, nif_drop, 0},
    {"rename", 3, nif_rename, 0},
    {"with_column", 3, nif_with_column, DIRTY},
    {"group_by", 3, nif_group_by, DIRTY},
    {"join", 6, nif_join, DIRTY},
    {"concat", 1, nif_concat, DIRTY},
    {"pivot", 5, nif_pivot, DIRTY},
    {"melt", 5, nif_melt, DIRTY},
    {"value_counts", 2, nif_value_counts, DIRTY},
    {"describe", 1, nif_describe, DIRTY},
    {"collect", 1, nif_collect, DIRTY},
    {"to_text", 2, nif_to_text, DIRTY},
    {"to_csv", 1, nif_to_csv, DIRTY},
    {"to_json", 1, nif_to_json, DIRTY},
    {"to_parquet", 1, nif_to_parquet, DIRTY},
    {"write_csv", 2, nif_write_csv, DIRTY},
    {"write_parquet", 2, nif_write_parquet, DIRTY},
    {"sql", 2, nif_sql, DIRTY},
    {"context_new", 0, nif_context_new, 0},
    {"context_register", 3, nif_context_register, DIRTY},
    {"context_unregister", 2, nif_context_unregister, DIRTY},
    {"context_tables", 1, nif_context_tables, 0},
    {"context_execute", 2, nif_context_execute, DIRTY},
};

ERL_NIF_INIT(Elixir.Molap.Native, functions, load, NULL, upgrade, NULL)
