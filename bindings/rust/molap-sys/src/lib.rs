// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! The C API of MOLAP, declared by hand after `api/include/molap.h`: see its comments for the semantics. Every
//! function returning a frame returns NULL on failure, every function returning an int -1, and `molap_last_error`
//! then gives the message (thread-local). Use the safe wrappers of the `molap` crate rather than these.
#![allow(non_camel_case_types)]

use std::os::raw::c_char;

/// A MOLAP data frame (opaque), released with `molap_free`.
#[repr(C)]
pub struct molap_frame {
    _private: [u8; 0],
    _marker: core::marker::PhantomData<(*mut u8, core::marker::PhantomPinned)>,
}

/// A frame being built from columns (opaque), released by `molap_builder_finish` or `molap_builder_free`.
#[repr(C)]
pub struct molap_builder {
    _private: [u8; 0],
    _marker: core::marker::PhantomData<(*mut u8, core::marker::PhantomPinned)>,
}

/// Frames registered under names to be queried in SQL (opaque), released with `molap_context_free`.
#[repr(C)]
pub struct molap_context {
    _private: [u8; 0],
    _marker: core::marker::PhantomData<(*mut u8, core::marker::PhantomPinned)>,
}

// On Windows with MSVC, molap.dll imported without an import library (build.rs copies it beside the programs)
#[cfg_attr(all(windows, target_env = "msvc"), link(name = "molap", kind = "raw-dylib"))]
unsafe extern "C" {
    // the library
    pub fn molap_version() -> *mut c_char;
    pub fn molap_last_error() -> *const c_char;
    pub fn molap_free(frame: *mut molap_frame);
    pub fn molap_clone(frame: *const molap_frame) -> *mut molap_frame;
    pub fn molap_string_free(s: *mut c_char);
    pub fn molap_bytes_free(bytes: *mut u8);

    // reading
    pub fn molap_read_csv(text: *const c_char, delimiter: c_char) -> *mut molap_frame;
    pub fn molap_read_csv_file(path: *const c_char, delimiter: c_char) -> *mut molap_frame;
    pub fn molap_read_json(text: *const c_char) -> *mut molap_frame;
    pub fn molap_read_parquet(bytes: *const u8, length: i64) -> *mut molap_frame;
    pub fn molap_read_parquet_file(path: *const c_char) -> *mut molap_frame;

    // building
    pub fn molap_builder_new(rows: i32) -> *mut molap_builder;
    pub fn molap_builder_add_f64(
        b: *mut molap_builder,
        name: *const c_char,
        values: *const f64,
        validity: *const u8,
    ) -> i32;
    pub fn molap_builder_add_i32(
        b: *mut molap_builder,
        name: *const c_char,
        values: *const i32,
        validity: *const u8,
    ) -> i32;
    pub fn molap_builder_add_i64(
        b: *mut molap_builder,
        name: *const c_char,
        values: *const i64,
        validity: *const u8,
    ) -> i32;
    pub fn molap_builder_add_bool(
        b: *mut molap_builder,
        name: *const c_char,
        values: *const u8,
        validity: *const u8,
    ) -> i32;
    pub fn molap_builder_add_str(b: *mut molap_builder, name: *const c_char, values: *const *const c_char) -> i32;
    /// Days since 1970-01-01.
    pub fn molap_builder_add_date(
        b: *mut molap_builder,
        name: *const c_char,
        values: *const i32,
        validity: *const u8,
    ) -> i32;
    /// Microseconds since 1970-01-01T00:00, of no time zone.
    pub fn molap_builder_add_datetime(
        b: *mut molap_builder,
        name: *const c_char,
        values: *const i64,
        validity: *const u8,
    ) -> i32;
    pub fn molap_builder_finish(b: *mut molap_builder) -> *mut molap_frame;
    pub fn molap_builder_free(b: *mut molap_builder);

    // shape and columns
    pub fn molap_height(frame: *const molap_frame) -> i64;
    pub fn molap_width(frame: *const molap_frame) -> i32;
    pub fn molap_column_name(frame: *const molap_frame, index: i32) -> *mut c_char;
    pub fn molap_column_type(frame: *const molap_frame, name: *const c_char) -> *mut c_char;
    pub fn molap_column_f64(
        frame: *const molap_frame,
        name: *const c_char,
        out: *mut f64,
        validity_out: *mut u8,
    ) -> i32;
    pub fn molap_column_i32(
        frame: *const molap_frame,
        name: *const c_char,
        out: *mut i32,
        validity_out: *mut u8,
    ) -> i32;
    pub fn molap_column_i64(
        frame: *const molap_frame,
        name: *const c_char,
        out: *mut i64,
        validity_out: *mut u8,
    ) -> i32;
    pub fn molap_column_bool(
        frame: *const molap_frame,
        name: *const c_char,
        out: *mut u8,
        validity_out: *mut u8,
    ) -> i32;
    pub fn molap_column_date(
        frame: *const molap_frame,
        name: *const c_char,
        out: *mut i32,
        validity_out: *mut u8,
    ) -> i32;
    pub fn molap_column_datetime(
        frame: *const molap_frame,
        name: *const c_char,
        out: *mut i64,
        validity_out: *mut u8,
    ) -> i32;
    pub fn molap_column_str(
        frame: *const molap_frame,
        name: *const c_char,
        offsets: *mut i64,
        validity_out: *mut u8,
    ) -> *mut c_char;

    // rows
    pub fn molap_head(frame: *const molap_frame, n: i64) -> *mut molap_frame;
    pub fn molap_tail(frame: *const molap_frame, n: i64) -> *mut molap_frame;
    pub fn molap_slice(frame: *const molap_frame, offset: i64, length: i64) -> *mut molap_frame;
    pub fn molap_filter(frame: *const molap_frame, expression: *const c_char) -> *mut molap_frame;
    pub fn molap_sort(
        frame: *const molap_frame,
        names: *const *const c_char,
        descending: *const u8,
        count: i32,
    ) -> *mut molap_frame;
    pub fn molap_unique(frame: *const molap_frame, names: *const *const c_char, count: i32) -> *mut molap_frame;
    pub fn molap_drop_nulls(frame: *const molap_frame, names: *const *const c_char, count: i32) -> *mut molap_frame;
    pub fn molap_fill_null_f64(frame: *const molap_frame, name: *const c_char, value: f64) -> *mut molap_frame;
    pub fn molap_fill_null_i64(frame: *const molap_frame, name: *const c_char, value: i64) -> *mut molap_frame;
    pub fn molap_fill_null_bool(frame: *const molap_frame, name: *const c_char, value: u8) -> *mut molap_frame;
    pub fn molap_fill_null_date(frame: *const molap_frame, name: *const c_char, epoch_days: i32) -> *mut molap_frame;
    pub fn molap_fill_null_datetime(
        frame: *const molap_frame,
        name: *const c_char,
        epoch_micros: i64,
    ) -> *mut molap_frame;
    pub fn molap_fill_null_str(
        frame: *const molap_frame,
        name: *const c_char,
        value: *const c_char,
    ) -> *mut molap_frame;

    // columns
    pub fn molap_select(frame: *const molap_frame, names: *const *const c_char, count: i32) -> *mut molap_frame;
    pub fn molap_drop(frame: *const molap_frame, names: *const *const c_char, count: i32) -> *mut molap_frame;
    pub fn molap_rename(frame: *const molap_frame, from: *const c_char, to: *const c_char) -> *mut molap_frame;
    pub fn molap_with_column(
        frame: *const molap_frame,
        name: *const c_char,
        expression: *const c_char,
    ) -> *mut molap_frame;

    // groups, joins
    pub fn molap_group_by(
        frame: *const molap_frame,
        keys: *const *const c_char,
        key_count: i32,
        aggregations: *const *const c_char,
        aggregation_count: i32,
    ) -> *mut molap_frame;
    pub fn molap_join(
        frame: *const molap_frame,
        other: *const molap_frame,
        left_on: *const *const c_char,
        right_on: *const *const c_char,
        count: i32,
        how: *const c_char,
        suffix: *const c_char,
    ) -> *mut molap_frame;
    pub fn molap_concat(frames: *const *const molap_frame, count: i32) -> *mut molap_frame;

    // reshaping and statistics
    pub fn molap_pivot(
        frame: *const molap_frame,
        index: *const *const c_char,
        index_count: i32,
        columns: *const c_char,
        values: *const c_char,
        aggregate: *const c_char,
    ) -> *mut molap_frame;
    pub fn molap_melt(
        frame: *const molap_frame,
        ids: *const *const c_char,
        id_count: i32,
        values: *const *const c_char,
        value_count: i32,
        variable_name: *const c_char,
        value_name: *const c_char,
    ) -> *mut molap_frame;
    pub fn molap_value_counts(frame: *const molap_frame, name: *const c_char) -> *mut molap_frame;
    pub fn molap_describe(frame: *const molap_frame) -> *mut molap_frame;
    pub fn molap_collect(frame: *const molap_frame) -> *mut molap_frame;

    // output
    pub fn molap_to_text(frame: *const molap_frame, max_rows: i32) -> *mut c_char;
    pub fn molap_to_csv(frame: *const molap_frame) -> *mut c_char;
    pub fn molap_to_json(frame: *const molap_frame) -> *mut c_char;
    pub fn molap_write_csv_file(frame: *const molap_frame, path: *const c_char) -> i32;
    pub fn molap_write_parquet_file(frame: *const molap_frame, path: *const c_char) -> i32;
    pub fn molap_to_parquet(frame: *const molap_frame, length: *mut i64) -> *mut u8;

    // SQL
    pub fn molap_sql(frame: *const molap_frame, query: *const c_char) -> *mut molap_frame;
    pub fn molap_context_new() -> *mut molap_context;
    pub fn molap_context_free(context: *mut molap_context);
    /// 0, or -1 on error
    pub fn molap_context_register(context: *mut molap_context, name: *const c_char, frame: *const molap_frame) -> i32;
    /// 1 if a frame was registered under the name, 0 if none, -1 on error
    pub fn molap_context_unregister(context: *mut molap_context, name: *const c_char) -> i32;
    /// The names one per line
    pub fn molap_context_tables(context: *const molap_context) -> *mut c_char;
    pub fn molap_context_execute(context: *const molap_context, query: *const c_char) -> *mut molap_frame;
}
