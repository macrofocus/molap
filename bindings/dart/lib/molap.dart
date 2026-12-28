// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

/// MOLAP data frames in Dart: a binding with dart:ffi over the C library of MOLAP (`molap.h`).
///
/// A [DataFrame] holds a handle to a MOLAP frame, released when the frame is garbage collected (a
/// `NativeFinalizer`) or at once by [DataFrame.dispose]. Every operation returns a new frame and leaves its input as
/// it was. Expressions are in MOLAP's language: `"price > 100 AND city = 'Zurich'"`, `"price * quantity"`. Frames are
/// queried in SQL by [DataFrame.sql] (the table `self`) and, several under names, by a [SqlContext].
library;

export 'src/frame.dart';
