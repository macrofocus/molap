// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The C API of MOLAP (api/include/molap.h), declared by hand for dart:ffi. See its comments for the semantics.
// The functions are @Native, in the code asset of this library: libmolap, which hook/build.dart gives Dart (the one
// of the user-define lib, else the one built in the repository, else the archive of the platform it downloads).
@DefaultAsset('package:molap/src/bindings.dart')
library;

import 'dart:ffi';

import 'package:ffi/ffi.dart';

/// A MOLAP frame (opaque), released with molap_free.
final class MolapFrame extends Opaque {}

/// A frame being built from columns (opaque), released by molap_builder_finish or molap_builder_free.
final class MolapBuilder extends Opaque {}

/// A SQL context (opaque): frames under names, released with molap_context_free.
final class MolapContext extends Opaque {}

typedef Frame = Pointer<MolapFrame>;
typedef Str = Pointer<Utf8>;
typedef Strs = Pointer<Pointer<Utf8>>;

// the library
@Native<Str Function()>(symbol: 'molap_version')
external Str molapVersion();
@Native<Str Function()>(symbol: 'molap_last_error')
external Str molapLastError();
@Native<Void Function(Pointer<Void>)>(symbol: 'molap_free')
external void molapFree(Pointer<Void> a0);
final molapFreePointer = Native.addressOf<NativeFunction<Void Function(Pointer<Void>)>>(molapFree);
@Native<Frame Function(Frame)>(symbol: 'molap_clone')
external Frame molapClone(Frame a0);
@Native<Void Function(Str)>(symbol: 'molap_string_free')
external void molapStringFree(Str a0);
@Native<Void Function(Pointer<Uint8>)>(symbol: 'molap_bytes_free')
external void molapBytesFree(Pointer<Uint8> a0);

// reading
@Native<Frame Function(Str, Char)>(symbol: 'molap_read_csv')
external Frame molapReadCsv(Str a0, int a1);
@Native<Frame Function(Str, Char)>(symbol: 'molap_read_csv_file')
external Frame molapReadCsvFile(Str a0, int a1);
@Native<Frame Function(Str)>(symbol: 'molap_read_json')
external Frame molapReadJson(Str a0);
@Native<Frame Function(Pointer<Uint8>, Int64)>(symbol: 'molap_read_parquet')
external Frame molapReadParquet(Pointer<Uint8> a0, int a1);
@Native<Frame Function(Str)>(symbol: 'molap_read_parquet_file')
external Frame molapReadParquetFile(Str a0);

// building
@Native<Pointer<MolapBuilder> Function(Int32)>(symbol: 'molap_builder_new')
external Pointer<MolapBuilder> molapBuilderNew(int a0);
@Native<Int32 Function(Pointer<MolapBuilder>, Str, Pointer<Double>, Pointer<Uint8>)>(symbol: 'molap_builder_add_f64')
external int molapBuilderAddF64(Pointer<MolapBuilder> a0, Str a1, Pointer<Double> a2, Pointer<Uint8> a3);
@Native<Int32 Function(Pointer<MolapBuilder>, Str, Pointer<Int32>, Pointer<Uint8>)>(symbol: 'molap_builder_add_i32')
external int molapBuilderAddI32(Pointer<MolapBuilder> a0, Str a1, Pointer<Int32> a2, Pointer<Uint8> a3);
@Native<Int32 Function(Pointer<MolapBuilder>, Str, Pointer<Int64>, Pointer<Uint8>)>(symbol: 'molap_builder_add_i64')
external int molapBuilderAddI64(Pointer<MolapBuilder> a0, Str a1, Pointer<Int64> a2, Pointer<Uint8> a3);
@Native<Int32 Function(Pointer<MolapBuilder>, Str, Pointer<Uint8>, Pointer<Uint8>)>(symbol: 'molap_builder_add_bool')
external int molapBuilderAddBool(Pointer<MolapBuilder> a0, Str a1, Pointer<Uint8> a2, Pointer<Uint8> a3);
@Native<Int32 Function(Pointer<MolapBuilder>, Str, Strs)>(symbol: 'molap_builder_add_str')
external int molapBuilderAddStr(Pointer<MolapBuilder> a0, Str a1, Strs a2);
@Native<Int32 Function(Pointer<MolapBuilder>, Str, Pointer<Int32>, Pointer<Uint8>)>(symbol: 'molap_builder_add_date')
external int molapBuilderAddDate(Pointer<MolapBuilder> a0, Str a1, Pointer<Int32> a2, Pointer<Uint8> a3);
@Native<Int32 Function(Pointer<MolapBuilder>, Str, Pointer<Int64>, Pointer<Uint8>)>(
    symbol: 'molap_builder_add_datetime')
external int molapBuilderAddDatetime(Pointer<MolapBuilder> a0, Str a1, Pointer<Int64> a2, Pointer<Uint8> a3);
@Native<Void Function(Pointer<MolapBuilder>)>(symbol: 'molap_builder_free')
external void molapBuilderFree(Pointer<MolapBuilder> a0);
@Native<Frame Function(Pointer<MolapBuilder>)>(symbol: 'molap_builder_finish')
external Frame molapBuilderFinish(Pointer<MolapBuilder> a0);

// shape and columns
@Native<Int64 Function(Frame)>(symbol: 'molap_height', isLeaf: true)
external int molapHeight(Frame a0);
@Native<Int32 Function(Frame)>(symbol: 'molap_width', isLeaf: true)
external int molapWidth(Frame a0);
@Native<Str Function(Frame, Int32)>(symbol: 'molap_column_name')
external Str molapColumnName(Frame a0, int a1);
@Native<Str Function(Frame, Str)>(symbol: 'molap_column_type')
external Str molapColumnType(Frame a0, Str a1);
@Native<Int32 Function(Frame, Str, Pointer<Double>, Pointer<Uint8>)>(symbol: 'molap_column_f64')
external int molapColumnF64(Frame a0, Str a1, Pointer<Double> a2, Pointer<Uint8> a3);
@Native<Int32 Function(Frame, Str, Pointer<Int32>, Pointer<Uint8>)>(symbol: 'molap_column_i32')
external int molapColumnI32(Frame a0, Str a1, Pointer<Int32> a2, Pointer<Uint8> a3);
@Native<Int32 Function(Frame, Str, Pointer<Int64>, Pointer<Uint8>)>(symbol: 'molap_column_i64')
external int molapColumnI64(Frame a0, Str a1, Pointer<Int64> a2, Pointer<Uint8> a3);
@Native<Int32 Function(Frame, Str, Pointer<Uint8>, Pointer<Uint8>)>(symbol: 'molap_column_bool')
external int molapColumnBool(Frame a0, Str a1, Pointer<Uint8> a2, Pointer<Uint8> a3);
@Native<Int32 Function(Frame, Str, Pointer<Int32>, Pointer<Uint8>)>(symbol: 'molap_column_date')
external int molapColumnDate(Frame a0, Str a1, Pointer<Int32> a2, Pointer<Uint8> a3);
@Native<Int32 Function(Frame, Str, Pointer<Int64>, Pointer<Uint8>)>(symbol: 'molap_column_datetime')
external int molapColumnDatetime(Frame a0, Str a1, Pointer<Int64> a2, Pointer<Uint8> a3);
@Native<Str Function(Frame, Str, Pointer<Int64>, Pointer<Uint8>)>(symbol: 'molap_column_str')
external Str molapColumnStr(Frame a0, Str a1, Pointer<Int64> a2, Pointer<Uint8> a3);

// rows
@Native<Frame Function(Frame, Int64)>(symbol: 'molap_head')
external Frame molapHead(Frame a0, int a1);
@Native<Frame Function(Frame, Int64)>(symbol: 'molap_tail')
external Frame molapTail(Frame a0, int a1);
@Native<Frame Function(Frame, Int64, Int64)>(symbol: 'molap_slice')
external Frame molapSlice(Frame a0, int a1, int a2);
@Native<Frame Function(Frame, Str)>(symbol: 'molap_filter')
external Frame molapFilter(Frame a0, Str a1);
@Native<Frame Function(Frame, Strs, Pointer<Uint8>, Int32)>(symbol: 'molap_sort')
external Frame molapSort(Frame a0, Strs a1, Pointer<Uint8> a2, int a3);
@Native<Frame Function(Frame, Strs, Int32)>(symbol: 'molap_unique')
external Frame molapUnique(Frame a0, Strs a1, int a2);
@Native<Frame Function(Frame, Strs, Int32)>(symbol: 'molap_drop_nulls')
external Frame molapDropNulls(Frame a0, Strs a1, int a2);
@Native<Frame Function(Frame, Str, Double)>(symbol: 'molap_fill_null_f64')
external Frame molapFillNullF64(Frame a0, Str a1, double a2);
@Native<Frame Function(Frame, Str, Int64)>(symbol: 'molap_fill_null_i64')
external Frame molapFillNullI64(Frame a0, Str a1, int a2);
@Native<Frame Function(Frame, Str, Uint8)>(symbol: 'molap_fill_null_bool')
external Frame molapFillNullBool(Frame a0, Str a1, int a2);
@Native<Frame Function(Frame, Str, Str)>(symbol: 'molap_fill_null_str')
external Frame molapFillNullStr(Frame a0, Str a1, Str a2);

// columns
@Native<Frame Function(Frame, Strs, Int32)>(symbol: 'molap_select')
external Frame molapSelect(Frame a0, Strs a1, int a2);
@Native<Frame Function(Frame, Strs, Int32)>(symbol: 'molap_drop')
external Frame molapDrop(Frame a0, Strs a1, int a2);
@Native<Frame Function(Frame, Str, Str)>(symbol: 'molap_rename')
external Frame molapRename(Frame a0, Str a1, Str a2);
@Native<Frame Function(Frame, Str, Str)>(symbol: 'molap_with_column')
external Frame molapWithColumn(Frame a0, Str a1, Str a2);

// groups, joins
@Native<Frame Function(Frame, Strs, Int32, Strs, Int32)>(symbol: 'molap_group_by')
external Frame molapGroupBy(Frame a0, Strs a1, int a2, Strs a3, int a4);
@Native<Frame Function(Frame, Frame, Strs, Strs, Int32, Str, Str)>(symbol: 'molap_join')
external Frame molapJoin(Frame a0, Frame a1, Strs a2, Strs a3, int a4, Str a5, Str a6);
@Native<Frame Function(Pointer<Frame>, Int32)>(symbol: 'molap_concat')
external Frame molapConcat(Pointer<Frame> a0, int a1);

// reshaping and statistics
@Native<Frame Function(Frame, Strs, Int32, Str, Str, Str)>(symbol: 'molap_pivot')
external Frame molapPivot(Frame a0, Strs a1, int a2, Str a3, Str a4, Str a5);
@Native<Frame Function(Frame, Strs, Int32, Strs, Int32, Str, Str)>(symbol: 'molap_melt')
external Frame molapMelt(Frame a0, Strs a1, int a2, Strs a3, int a4, Str a5, Str a6);
@Native<Frame Function(Frame, Str)>(symbol: 'molap_value_counts')
external Frame molapValueCounts(Frame a0, Str a1);
@Native<Frame Function(Frame)>(symbol: 'molap_describe')
external Frame molapDescribe(Frame a0);
@Native<Frame Function(Frame)>(symbol: 'molap_collect')
external Frame molapCollect(Frame a0);

// output
@Native<Str Function(Frame, Int32)>(symbol: 'molap_to_text')
external Str molapToText(Frame a0, int a1);
@Native<Str Function(Frame)>(symbol: 'molap_to_csv')
external Str molapToCsv(Frame a0);
@Native<Str Function(Frame)>(symbol: 'molap_to_json')
external Str molapToJson(Frame a0);
@Native<Int32 Function(Frame, Str)>(symbol: 'molap_write_csv_file')
external int molapWriteCsvFile(Frame a0, Str a1);
@Native<Int32 Function(Frame, Str)>(symbol: 'molap_write_parquet_file')
external int molapWriteParquetFile(Frame a0, Str a1);
@Native<Pointer<Uint8> Function(Frame, Pointer<Int64>)>(symbol: 'molap_to_parquet')
external Pointer<Uint8> molapToParquet(Frame a0, Pointer<Int64> a1);

// SQL
typedef Context = Pointer<MolapContext>;
@Native<Frame Function(Frame, Str)>(symbol: 'molap_sql')
external Frame molapSql(Frame a0, Str a1);
@Native<Context Function()>(symbol: 'molap_context_new')
external Context molapContextNew();
@Native<Void Function(Pointer<Void>)>(symbol: 'molap_context_free')
external void molapContextFree(Pointer<Void> a0);
final molapContextFreePointer = Native.addressOf<NativeFunction<Void Function(Pointer<Void>)>>(molapContextFree);
@Native<Int32 Function(Context, Str, Frame)>(symbol: 'molap_context_register')
external int molapContextRegister(Context a0, Str a1, Frame a2);
@Native<Int32 Function(Context, Str)>(symbol: 'molap_context_unregister')
external int molapContextUnregister(Context a0, Str a1);
@Native<Str Function(Context)>(symbol: 'molap_context_tables')
external Str molapContextTables(Context a0);
@Native<Frame Function(Context, Str)>(symbol: 'molap_context_execute')
external Frame molapContextExecute(Context a0, Str a1);
