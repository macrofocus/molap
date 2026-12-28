/*
 * The R binding of MOLAP: .Call entry points over the C library (molap.h). A frame is an external pointer of class
 * "molap_frame" whose finalizer releases the handle (molap_free); a context of SQL one of class "molap_context",
 * released by molap_context_free.
 *
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
#define R_NO_REMAP
#include <R.h>
#include <Rinternals.h>
#include <R_ext/Rdynload.h>
#include <string.h>
#include <stdint.h>
#include <math.h>
#include "molap.h"

/* ---- handles ----------------------------------------------------------------------------------------------------- */

static SEXP frame_class = NULL;
static SEXP context_class = NULL;

static void frame_finalizer(SEXP ptr) {
    molap_frame *frame = (molap_frame *) R_ExternalPtrAddr(ptr);
    if (frame != NULL) {
        molap_free(frame);
        R_ClearExternalPtr(ptr);
    }
}

static void fail(void) {
    const char *message = molap_last_error();
    Rf_error("%s", message != NULL ? message : "MOLAP: unknown error");
}

/* The handle as an R object of class molap_frame, or an error of MOLAP if NULL. */
static SEXP wrap(molap_frame *frame) {
    if (frame == NULL) fail();
    SEXP ptr = PROTECT(R_MakeExternalPtr(frame, R_NilValue, R_NilValue));
    R_RegisterCFinalizerEx(ptr, frame_finalizer, TRUE);
    Rf_setAttrib(ptr, R_ClassSymbol, frame_class);
    UNPROTECT(1);
    return ptr;
}

static molap_frame *unwrap(SEXP x) {
    if (TYPEOF(x) != EXTPTRSXP || !Rf_inherits(x, "molap_frame")) Rf_error("not a molap_frame");
    molap_frame *frame = (molap_frame *) R_ExternalPtrAddr(x);
    if (frame == NULL) Rf_error("this molap_frame is no longer valid (frames do not survive saving and restoring a session)");
    return frame;
}

static void context_finalizer(SEXP ptr) {
    molap_context *context = (molap_context *) R_ExternalPtrAddr(ptr);
    if (context != NULL) {
        molap_context_free(context);
        R_ClearExternalPtr(ptr);
    }
}

static molap_context *unwrap_context(SEXP x) {
    if (TYPEOF(x) != EXTPTRSXP || !Rf_inherits(x, "molap_context")) Rf_error("not a molap_context");
    molap_context *context = (molap_context *) R_ExternalPtrAddr(x);
    if (context == NULL) Rf_error("this molap_context is no longer valid (closed, or restored from a saved session)");
    return context;
}

static const char *str1(SEXP x, const char *what) {
    if (!Rf_isString(x) || Rf_length(x) != 1 || STRING_ELT(x, 0) == NA_STRING) Rf_error("%s must be one string", what);
    return Rf_translateCharUTF8(STRING_ELT(x, 0));
}

static const char *str_or_null(SEXP x, const char *what) {
    return Rf_isNull(x) ? NULL : str1(x, what);
}

/* A character vector as const char *[] (freed by R at the end of the call). */
static const char *const *strs(SEXP x, const char *what) {
    if (Rf_isNull(x) || Rf_length(x) == 0) return NULL;
    if (!Rf_isString(x)) Rf_error("%s must be a character vector", what);
    R_xlen_t n = XLENGTH(x);
    const char **out = (const char **) R_alloc((size_t) n, sizeof(char *));
    for (R_xlen_t i = 0; i < n; i++) {
        if (STRING_ELT(x, i) == NA_STRING) Rf_error("%s must not contain NA", what);
        out[i] = Rf_translateCharUTF8(STRING_ELT(x, i));
    }
    return out;
}

static int32_t count(SEXP x) { return Rf_isNull(x) ? 0 : (int32_t) Rf_length(x); }

static SEXP take_string(char *s) {
    if (s == NULL) fail();
    SEXP out = PROTECT(Rf_allocVector(STRSXP, 1));
    SET_STRING_ELT(out, 0, Rf_mkCharCE(s, CE_UTF8));
    molap_string_free(s);
    UNPROTECT(1);
    return out;
}

static void check(int32_t status) {
    if (status != 0) fail();
}

/* ---- the library ------------------------------------------------------------------------------------------------- */

SEXP r_molap_version(void) { return take_string(molap_version()); }

SEXP r_molap_valid(SEXP x) {
    return Rf_ScalarLogical(TYPEOF(x) == EXTPTRSXP && R_ExternalPtrAddr(x) != NULL);
}

/* ---- reading ----------------------------------------------------------------------------------------------------- */

static char delimiter(SEXP d) {
    const char *s = str1(d, "delim");
    if (strlen(s) != 1) Rf_error("delim must be one ASCII character");
    return s[0];
}

SEXP r_molap_read_csv(SEXP text, SEXP delim) { return wrap(molap_read_csv(str1(text, "text"), delimiter(delim))); }

SEXP r_molap_read_csv_file(SEXP path, SEXP delim) {
    return wrap(molap_read_csv_file(R_ExpandFileName(str1(path, "path")), delimiter(delim)));
}

SEXP r_molap_read_json(SEXP text) { return wrap(molap_read_json(str1(text, "text"))); }

SEXP r_molap_read_parquet(SEXP bytes) {
    if (TYPEOF(bytes) != RAWSXP) Rf_error("bytes must be a raw vector");
    return wrap(molap_read_parquet(RAW(bytes), (int64_t) XLENGTH(bytes)));
}

SEXP r_molap_read_parquet_file(SEXP path) { return wrap(molap_read_parquet_file(R_ExpandFileName(str1(path, "path")))); }

/* ---- building ---------------------------------------------------------------------------------------------------- */

/* A frame of a named list of vectors (double, integer, logical, character) of the same length. */
SEXP r_molap_from_columns(SEXP columns) {
    if (TYPEOF(columns) != VECSXP) Rf_error("columns must be a list");
    SEXP names = Rf_getAttrib(columns, R_NamesSymbol);
    R_xlen_t k = XLENGTH(columns);
    if (k > 0 && Rf_isNull(names)) Rf_error("columns must be named");
    R_xlen_t rows = k > 0 ? XLENGTH(VECTOR_ELT(columns, 0)) : 0;
    if (rows > INT32_MAX) Rf_error("too many rows");
    for (R_xlen_t j = 0; j < k; j++) {
        if (XLENGTH(VECTOR_ELT(columns, j)) != rows) Rf_error("the columns must have the same length");
        SEXP v = VECTOR_ELT(columns, j);
        SEXPTYPE t = TYPEOF(v);
        if ((Rf_inherits(v, "Date") || Rf_inherits(v, "POSIXct")) && t != REALSXP && t != INTSXP)
            Rf_error("column '%s': a date that is not a number", Rf_translateCharUTF8(STRING_ELT(names, j)));
        if (t != REALSXP && t != INTSXP && t != LGLSXP && t != STRSXP)
            Rf_error("column '%s': not a double, integer, logical or character vector", Rf_translateCharUTF8(STRING_ELT(names, j)));
    }
    /* everything allocated by R before the builder, so that no R error leaves it behind */
    size_t room = (size_t) (rows > 0 ? rows : 1);
    uint8_t *validity = (uint8_t *) R_alloc(room, 1);
    uint8_t *flags = (uint8_t *) R_alloc(room, 1);
    int32_t *days = (int32_t *) R_alloc(room, sizeof(int32_t));
    int64_t *micros = (int64_t *) R_alloc(room, sizeof(int64_t));
    const char **texts = (const char **) R_alloc(room, sizeof(char *));
    const char **column_names = (const char **) R_alloc((size_t) (k > 0 ? k : 1), sizeof(char *));
    for (R_xlen_t j = 0; j < k; j++) column_names[j] = Rf_translateCharUTF8(STRING_ELT(names, j));
    molap_builder *b = molap_builder_new((int32_t) rows);
    if (b == NULL) fail();
    for (R_xlen_t j = 0; j < k; j++) {
        SEXP v = VECTOR_ELT(columns, j);
        const char *name = column_names[j];
        int nulls = 0;
        int32_t status = 0;
        if (Rf_inherits(v, "Date") || Rf_inherits(v, "POSIXct")) {
            /* Date: days since 1970-01-01 (a fraction of a day dropped); POSIXct: seconds since 1970-01-01 UTC, as
             * microseconds of a date-time of no time zone (its time in UTC) */
            int date = Rf_inherits(v, "Date");
            for (R_xlen_t i = 0; i < rows; i++) {
                double x = TYPEOF(v) == INTSXP ? (INTEGER(v)[i] == NA_INTEGER ? NA_REAL : INTEGER(v)[i]) : REAL(v)[i];
                validity[i] = ISNAN(x) || !R_FINITE(x) ? 0 : 1;
                nulls |= !validity[i];
                if (date) days[i] = validity[i] ? (int32_t) floor(x) : 0;
                else micros[i] = validity[i] ? (int64_t) llround(x * 1e6) : 0;
            }
            status = date ? molap_builder_add_date(b, name, days, nulls ? validity : NULL)
                          : molap_builder_add_datetime(b, name, micros, nulls ? validity : NULL);
            if (status != 0) {
                molap_builder_free(b);
                fail();
            }
            continue;
        }
        switch (TYPEOF(v)) {
            case REALSXP: {
                const double *x = REAL(v);
                for (R_xlen_t i = 0; i < rows; i++) {
                    /* NA is a null, NaN a number */
                    validity[i] = R_IsNA(x[i]) ? 0 : 1;
                    nulls |= !validity[i];
                }
                status = molap_builder_add_f64(b, name, x, nulls ? validity : NULL);
                break;
            }
            case INTSXP: {
                const int *x = INTEGER(v);
                for (R_xlen_t i = 0; i < rows; i++) {
                    validity[i] = x[i] == NA_INTEGER ? 0 : 1;
                    nulls |= !validity[i];
                }
                status = molap_builder_add_i32(b, name, (const int32_t *) x, nulls ? validity : NULL);
                break;
            }
            case LGLSXP: {
                const int *x = LOGICAL(v);
                for (R_xlen_t i = 0; i < rows; i++) {
                    validity[i] = x[i] == NA_LOGICAL ? 0 : 1;
                    nulls |= !validity[i];
                    flags[i] = x[i] == 1;
                }
                status = molap_builder_add_bool(b, name, flags, nulls ? validity : NULL);
                break;
            }
            default: {
                for (R_xlen_t i = 0; i < rows; i++) {
                    SEXP s = STRING_ELT(v, i);
                    /* translations allocate with R_alloc, which fails with an R error only when memory runs out */
                    texts[i] = s == NA_STRING ? NULL : Rf_translateCharUTF8(s);
                }
                status = molap_builder_add_str(b, name, (const char *const *) texts);
            }
        }
        if (status != 0) {
            molap_builder_free(b);
            fail();
        }
    }
    return wrap(molap_builder_finish(b));
}

/* ---- shape and values -------------------------------------------------------------------------------------------- */

SEXP r_molap_height(SEXP x) {
    int64_t h = molap_height(unwrap(x));
    if (h < 0) fail();
    return Rf_ScalarReal((double) h);
}

SEXP r_molap_width(SEXP x) {
    int32_t w = molap_width(unwrap(x));
    if (w < 0) fail();
    return Rf_ScalarInteger(w);
}

SEXP r_molap_names(SEXP x) {
    molap_frame *frame = unwrap(x);
    int32_t w = molap_width(frame);
    SEXP out = PROTECT(Rf_allocVector(STRSXP, w));
    for (int32_t i = 0; i < w; i++) {
        char *name = molap_column_name(frame, i);
        if (name == NULL) fail();
        SET_STRING_ELT(out, i, Rf_mkCharCE(name, CE_UTF8));
        molap_string_free(name);
    }
    UNPROTECT(1);
    return out;
}

SEXP r_molap_type(SEXP x, SEXP name) { return take_string(molap_column_type(unwrap(x), str1(name, "name"))); }

/* The values of a column: double (f64, f32, i64), integer (i32, i16, i8), logical (bool), Date (date), POSIXct in UTC
 * (datetime, instant), else character. */
SEXP r_molap_column(SEXP x, SEXP name) {
    molap_frame *frame = unwrap(x);
    const char *column = str1(name, "name");
    char *returned = molap_column_type(frame, column);
    if (returned == NULL) fail();
    char *type = R_alloc(strlen(returned) + 1, 1);
    strcpy(type, returned);
    molap_string_free(returned);
    int64_t n = molap_height(frame);
    uint8_t *valid = (uint8_t *) R_alloc((size_t) (n > 0 ? n : 1), 1);
    SEXP out;
    if (!strcmp(type, "f64") || !strcmp(type, "f32")) {
        out = PROTECT(Rf_allocVector(REALSXP, (R_xlen_t) n));
        check(molap_column_f64(frame, column, REAL(out), valid));
        double *v = REAL(out);
        for (int64_t i = 0; i < n; i++) if (!valid[i]) v[i] = NA_REAL;
    } else if (!strcmp(type, "i64")) {
        out = PROTECT(Rf_allocVector(REALSXP, (R_xlen_t) n));
        int64_t *tmp = (int64_t *) R_alloc((size_t) (n > 0 ? n : 1), sizeof(int64_t));
        check(molap_column_i64(frame, column, tmp, valid));
        double *v = REAL(out);
        for (int64_t i = 0; i < n; i++) v[i] = valid[i] ? (double) tmp[i] : NA_REAL;
    } else if (!strcmp(type, "i32") || !strcmp(type, "i16") || !strcmp(type, "i8")) {
        out = PROTECT(Rf_allocVector(INTSXP, (R_xlen_t) n));
        check(molap_column_i32(frame, column, (int32_t *) INTEGER(out), valid));
        int *v = INTEGER(out);
        for (int64_t i = 0; i < n; i++) if (!valid[i]) v[i] = NA_INTEGER;
    } else if (!strcmp(type, "bool")) {
        out = PROTECT(Rf_allocVector(LGLSXP, (R_xlen_t) n));
        uint8_t *tmp = (uint8_t *) R_alloc((size_t) (n > 0 ? n : 1), 1);
        check(molap_column_bool(frame, column, tmp, valid));
        int *v = LOGICAL(out);
        for (int64_t i = 0; i < n; i++) v[i] = valid[i] ? tmp[i] != 0 : NA_LOGICAL;
    } else if (!strcmp(type, "date")) {
        out = PROTECT(Rf_allocVector(REALSXP, (R_xlen_t) n));
        int32_t *tmp = (int32_t *) R_alloc((size_t) (n > 0 ? n : 1), sizeof(int32_t));
        check(molap_column_date(frame, column, tmp, valid));
        double *v = REAL(out);
        for (int64_t i = 0; i < n; i++) v[i] = valid[i] ? (double) tmp[i] : NA_REAL;
        Rf_setAttrib(out, R_ClassSymbol, Rf_mkString("Date"));
    } else if (!strcmp(type, "datetime") || !strcmp(type, "instant")) {
        out = PROTECT(Rf_allocVector(REALSXP, (R_xlen_t) n));
        int64_t *tmp = (int64_t *) R_alloc((size_t) (n > 0 ? n : 1), sizeof(int64_t));
        check(molap_column_datetime(frame, column, tmp, valid));
        double *v = REAL(out);
        for (int64_t i = 0; i < n; i++) v[i] = valid[i] ? (double) tmp[i] / 1e6 : NA_REAL;
        SEXP cls = PROTECT(Rf_allocVector(STRSXP, 2));
        SET_STRING_ELT(cls, 0, Rf_mkChar("POSIXct"));
        SET_STRING_ELT(cls, 1, Rf_mkChar("POSIXt"));
        Rf_setAttrib(out, R_ClassSymbol, cls);
        Rf_setAttrib(out, Rf_install("tzone"), Rf_mkString("UTC"));
        UNPROTECT(1);
    } else {
        int64_t *offsets = (int64_t *) R_alloc((size_t) (n + 1), sizeof(int64_t));
        char *text = molap_column_str(frame, column, offsets, valid);
        if (text == NULL) fail();
        out = PROTECT(Rf_allocVector(STRSXP, (R_xlen_t) n));
        for (int64_t i = 0; i < n; i++) {
            if (!valid[i]) SET_STRING_ELT(out, i, NA_STRING);
            else SET_STRING_ELT(out, i, Rf_mkCharLenCE(text + offsets[i], (int) (offsets[i + 1] - offsets[i]), CE_UTF8));
        }
        molap_string_free(text);
    }
    UNPROTECT(1);
    return out;
}

/* ---- rows -------------------------------------------------------------------------------------------------------- */

SEXP r_molap_head(SEXP x, SEXP n) { return wrap(molap_head(unwrap(x), (int64_t) Rf_asReal(n))); }
SEXP r_molap_tail(SEXP x, SEXP n) { return wrap(molap_tail(unwrap(x), (int64_t) Rf_asReal(n))); }
SEXP r_molap_slice(SEXP x, SEXP offset, SEXP length) {
    return wrap(molap_slice(unwrap(x), (int64_t) Rf_asReal(offset), (int64_t) Rf_asReal(length)));
}
SEXP r_molap_filter(SEXP x, SEXP expression) { return wrap(molap_filter(unwrap(x), str1(expression, "expression"))); }

SEXP r_molap_sort(SEXP x, SEXP names, SEXP descending) {
    int32_t n = count(names);
    const uint8_t *desc = NULL;
    if (!Rf_isNull(descending)) {
        if (Rf_length(descending) != n) Rf_error("descending must have one value per column");
        uint8_t *d = (uint8_t *) R_alloc((size_t) (n > 0 ? n : 1), 1);
        for (int32_t i = 0; i < n; i++) d[i] = LOGICAL(descending)[i] == 1;
        desc = d;
    }
    return wrap(molap_sort(unwrap(x), strs(names, "columns"), desc, n));
}

SEXP r_molap_unique(SEXP x, SEXP names) { return wrap(molap_unique(unwrap(x), strs(names, "columns"), count(names))); }
SEXP r_molap_drop_nulls(SEXP x, SEXP names) { return wrap(molap_drop_nulls(unwrap(x), strs(names, "columns"), count(names))); }
SEXP r_molap_fill_null_f64(SEXP x, SEXP name, SEXP value) {
    return wrap(molap_fill_null_f64(unwrap(x), str1(name, "column"), Rf_asReal(value)));
}
SEXP r_molap_fill_null_i64(SEXP x, SEXP name, SEXP value) {
    double v = Rf_asReal(value);
    if (ISNAN(v)) Rf_error("value must not be NA");
    return wrap(molap_fill_null_i64(unwrap(x), str1(name, "column"), (int64_t) v));
}
SEXP r_molap_fill_null_bool(SEXP x, SEXP name, SEXP value) {
    int v = Rf_asLogical(value);
    if (v == NA_LOGICAL) Rf_error("value must not be NA");
    return wrap(molap_fill_null_bool(unwrap(x), str1(name, "column"), (uint8_t) (v != 0)));
}
SEXP r_molap_fill_null_str(SEXP x, SEXP name, SEXP value) {
    return wrap(molap_fill_null_str(unwrap(x), str1(name, "column"), str1(value, "value")));
}

/* ---- columns ----------------------------------------------------------------------------------------------------- */

SEXP r_molap_select(SEXP x, SEXP names) { return wrap(molap_select(unwrap(x), strs(names, "columns"), count(names))); }
SEXP r_molap_drop(SEXP x, SEXP names) { return wrap(molap_drop(unwrap(x), strs(names, "columns"), count(names))); }
SEXP r_molap_rename(SEXP x, SEXP from, SEXP to) { return wrap(molap_rename(unwrap(x), str1(from, "from"), str1(to, "to"))); }
SEXP r_molap_with_column(SEXP x, SEXP name, SEXP expression) {
    return wrap(molap_with_column(unwrap(x), str1(name, "name"), str1(expression, "expression")));
}

/* ---- groups, joins, reshaping ------------------------------------------------------------------------------------ */

SEXP r_molap_group_by(SEXP x, SEXP keys, SEXP aggregations) {
    return wrap(molap_group_by(unwrap(x), strs(keys, "keys"), count(keys), strs(aggregations, "aggregations"), count(aggregations)));
}

SEXP r_molap_join(SEXP x, SEXP other, SEXP left_on, SEXP right_on, SEXP how, SEXP suffix) {
    if (count(left_on) != count(right_on)) Rf_error("left_on and right_on must name as many columns");
    return wrap(molap_join(unwrap(x), unwrap(other), strs(left_on, "left_on"), strs(right_on, "right_on"), count(left_on),
                           str_or_null(how, "how"), str_or_null(suffix, "suffix")));
}

SEXP r_molap_concat(SEXP frames) {
    if (TYPEOF(frames) != VECSXP) Rf_error("frames must be a list");
    int32_t n = (int32_t) XLENGTH(frames);
    const molap_frame **all = (const molap_frame **) R_alloc((size_t) (n > 0 ? n : 1), sizeof(molap_frame *));
    for (int32_t i = 0; i < n; i++) all[i] = unwrap(VECTOR_ELT(frames, i));
    return wrap(molap_concat(all, n));
}

SEXP r_molap_pivot(SEXP x, SEXP index, SEXP columns, SEXP values, SEXP aggregate) {
    return wrap(molap_pivot(unwrap(x), strs(index, "index"), count(index), str1(columns, "columns"), str1(values, "values"),
                            str_or_null(aggregate, "aggregate")));
}

SEXP r_molap_melt(SEXP x, SEXP ids, SEXP values, SEXP variable_name, SEXP value_name) {
    return wrap(molap_melt(unwrap(x), strs(ids, "id_cols"), count(ids), strs(values, "value_cols"), count(values),
                           str_or_null(variable_name, "variable_name"), str_or_null(value_name, "value_name")));
}

SEXP r_molap_value_counts(SEXP x, SEXP name) { return wrap(molap_value_counts(unwrap(x), str1(name, "column"))); }
SEXP r_molap_describe(SEXP x) { return wrap(molap_describe(unwrap(x))); }
SEXP r_molap_collect(SEXP x) { return wrap(molap_collect(unwrap(x))); }

/* ---- output ------------------------------------------------------------------------------------------------------ */

SEXP r_molap_to_text(SEXP x, SEXP max_rows) { return take_string(molap_to_text(unwrap(x), Rf_asInteger(max_rows))); }
SEXP r_molap_to_csv(SEXP x) { return take_string(molap_to_csv(unwrap(x))); }
SEXP r_molap_to_json(SEXP x) { return take_string(molap_to_json(unwrap(x))); }
SEXP r_molap_write_csv_file(SEXP x, SEXP path) {
    check(molap_write_csv_file(unwrap(x), R_ExpandFileName(str1(path, "path"))));
    return R_NilValue;
}
SEXP r_molap_write_parquet_file(SEXP x, SEXP path) {
    check(molap_write_parquet_file(unwrap(x), R_ExpandFileName(str1(path, "path"))));
    return R_NilValue;
}
SEXP r_molap_to_parquet(SEXP x) {
    int64_t length = 0;
    uint8_t *bytes = molap_to_parquet(unwrap(x), &length);
    if (bytes == NULL) fail();
    SEXP out = PROTECT(Rf_allocVector(RAWSXP, (R_xlen_t) length));
    memcpy(RAW(out), bytes, (size_t) length);
    molap_bytes_free(bytes);
    UNPROTECT(1);
    return out;
}

/* ---- SQL --------------------------------------------------------------------------------------------------------- */

SEXP r_molap_sql(SEXP x, SEXP query) { return wrap(molap_sql(unwrap(x), str1(query, "query"))); }

SEXP r_molap_context_new(void) {
    molap_context *context = molap_context_new();
    if (context == NULL) fail();
    SEXP ptr = PROTECT(R_MakeExternalPtr(context, R_NilValue, R_NilValue));
    R_RegisterCFinalizerEx(ptr, context_finalizer, TRUE);
    Rf_setAttrib(ptr, R_ClassSymbol, context_class);
    UNPROTECT(1);
    return ptr;
}

/* Releases the context at once (the finalizer then does nothing). */
SEXP r_molap_context_close(SEXP x) {
    if (TYPEOF(x) != EXTPTRSXP || !Rf_inherits(x, "molap_context")) Rf_error("not a molap_context");
    context_finalizer(x);
    return R_NilValue;
}

SEXP r_molap_context_register(SEXP x, SEXP name, SEXP frame) {
    molap_context *context = unwrap_context(x);
    check(molap_context_register(context, str1(name, "name"), unwrap(frame)));
    return R_NilValue;
}

SEXP r_molap_context_unregister(SEXP x, SEXP name) {
    int32_t status = molap_context_unregister(unwrap_context(x), str1(name, "name"));
    if (status < 0) fail();
    return Rf_ScalarLogical(status == 1);
}

SEXP r_molap_context_tables(SEXP x) { return take_string(molap_context_tables(unwrap_context(x))); }

SEXP r_molap_context_execute(SEXP x, SEXP query) {
    return wrap(molap_context_execute(unwrap_context(x), str1(query, "query")));
}

/* ---- registration ------------------------------------------------------------------------------------------------ */

#define ENTRY(name, n) {#name, (DL_FUNC) &name, n}

static const R_CallMethodDef entries[] = {
    ENTRY(r_molap_version, 0), ENTRY(r_molap_valid, 1),
    ENTRY(r_molap_read_csv, 2), ENTRY(r_molap_read_csv_file, 2), ENTRY(r_molap_read_json, 1),
    ENTRY(r_molap_read_parquet, 1), ENTRY(r_molap_read_parquet_file, 1), ENTRY(r_molap_from_columns, 1),
    ENTRY(r_molap_height, 1), ENTRY(r_molap_width, 1), ENTRY(r_molap_names, 1), ENTRY(r_molap_type, 2),
    ENTRY(r_molap_column, 2),
    ENTRY(r_molap_head, 2), ENTRY(r_molap_tail, 2), ENTRY(r_molap_slice, 3), ENTRY(r_molap_filter, 2),
    ENTRY(r_molap_sort, 3), ENTRY(r_molap_unique, 2), ENTRY(r_molap_drop_nulls, 2),
    ENTRY(r_molap_fill_null_f64, 3), ENTRY(r_molap_fill_null_i64, 3), ENTRY(r_molap_fill_null_bool, 3),
    ENTRY(r_molap_fill_null_str, 3),
    ENTRY(r_molap_select, 2), ENTRY(r_molap_drop, 2), ENTRY(r_molap_rename, 3), ENTRY(r_molap_with_column, 3),
    ENTRY(r_molap_group_by, 3), ENTRY(r_molap_join, 6), ENTRY(r_molap_concat, 1), ENTRY(r_molap_pivot, 5),
    ENTRY(r_molap_melt, 5), ENTRY(r_molap_value_counts, 2), ENTRY(r_molap_describe, 1), ENTRY(r_molap_collect, 1),
    ENTRY(r_molap_to_text, 2), ENTRY(r_molap_to_csv, 1), ENTRY(r_molap_to_json, 1),
    ENTRY(r_molap_write_csv_file, 2), ENTRY(r_molap_write_parquet_file, 2), ENTRY(r_molap_to_parquet, 1),
    ENTRY(r_molap_sql, 2), ENTRY(r_molap_context_new, 0), ENTRY(r_molap_context_close, 1),
    ENTRY(r_molap_context_register, 3), ENTRY(r_molap_context_unregister, 2), ENTRY(r_molap_context_tables, 1),
    ENTRY(r_molap_context_execute, 2),
    {NULL, NULL, 0}
};

void R_init_molap(DllInfo *dll) {
    frame_class = Rf_mkString("molap_frame");
    R_PreserveObject(frame_class);
    context_class = Rf_mkString("molap_context");
    R_PreserveObject(context_class);
    R_registerRoutines(dll, NULL, entries, NULL, NULL);
    R_useDynamicSymbols(dll, FALSE);
}
