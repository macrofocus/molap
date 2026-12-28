// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0
using System.Reflection;
using System.Runtime.InteropServices;

namespace Molap;

/// <summary>A handle to a frame of the C library, released with <c>molap_free</c>.</summary>
internal sealed class FrameHandle : SafeHandle
{
    public FrameHandle() : base(IntPtr.Zero, ownsHandle: true) { }

    public override bool IsInvalid => handle == IntPtr.Zero;

    protected override bool ReleaseHandle()
    {
        Native.molap_free(handle);
        return true;
    }
}

/// <summary>A handle to an SQL context of the C library, released with <c>molap_context_free</c>.</summary>
internal sealed class ContextHandle : SafeHandle
{
    public ContextHandle() : base(IntPtr.Zero, ownsHandle: true) { }

    public override bool IsInvalid => handle == IntPtr.Zero;

    protected override bool ReleaseHandle()
    {
        Native.molap_context_free(handle);
        return true;
    }
}

/// <summary>The functions of molap.h, with LibraryImport (marshalling generated at compile time).</summary>
internal static unsafe partial class Native
{
    private const string Lib = "molap";

    /// <summary>The library named by MOLAP_LIB, else the one built in the repository, else the system's search.</summary>
    static Native()
    {
        NativeLibrary.SetDllImportResolver(typeof(Native).Assembly, Resolve);
    }

    private static IntPtr Resolve(string name, Assembly assembly, DllImportSearchPath? searchPath)
    {
        if (name != Lib) return IntPtr.Zero;
        var path = LibraryPath();
        if (path != null) return NativeLibrary.Load(path);
        return NativeLibrary.TryLoad("libmolap", assembly, searchPath, out var h) ? h : IntPtr.Zero;
    }

    /// <summary>
    /// Where libmolap is: MOLAP_LIB, else the library built in the repository for this machine
    /// (api/build/bin/&lt;target&gt;/releaseShared above the application), else null: then the one of the package
    /// (runtimes/&lt;rid&gt;/native), or the system's search.
    /// </summary>
    internal static string? LibraryPath()
    {
        var env = Environment.GetEnvironmentVariable("MOLAP_LIB");
        if (!string.IsNullOrEmpty(env)) return env;
        var relative = RepositoryLibrary();
        if (relative == null) return null;
        foreach (var start in new[] { AppContext.BaseDirectory, Directory.GetCurrentDirectory() })
        {
            for (var dir = new DirectoryInfo(start); dir != null; dir = dir.Parent)
            {
                var candidate = Path.Combine(dir.FullName, relative);
                if (File.Exists(candidate)) return candidate;
            }
        }
        return null;
    }

    /// <summary>The shared library the repository builds for this machine (Kotlin/Native's target), relative to its root.</summary>
    private static string? RepositoryLibrary()
    {
        var arm = RuntimeInformation.OSArchitecture == Architecture.Arm64;
        var x64 = RuntimeInformation.OSArchitecture == Architecture.X64;
        if (OperatingSystem.IsMacOS() && arm) return "api/build/bin/macosArm64/releaseShared/libmolap.dylib";
        if (OperatingSystem.IsLinux() && x64) return "api/build/bin/linuxX64/releaseShared/libmolap.so";
        if (OperatingSystem.IsLinux() && arm) return "api/build/bin/linuxArm64/releaseShared/libmolap.so";
        if (OperatingSystem.IsWindows() && x64) return "api/build/bin/mingwX64/releaseShared/molap.dll";
        return null;
    }

    // The library
    [LibraryImport(Lib)] internal static partial IntPtr molap_version();
    [LibraryImport(Lib)] internal static partial IntPtr molap_last_error();
    [LibraryImport(Lib)] internal static partial void molap_free(IntPtr frame);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_clone(FrameHandle frame);
    [LibraryImport(Lib)] internal static partial void molap_string_free(IntPtr s);
    [LibraryImport(Lib)] internal static partial void molap_bytes_free(IntPtr bytes);

    // Reading
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_read_csv(string text, byte delimiter);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_read_csv_file(string path, byte delimiter);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_read_json(string text);
    [LibraryImport(Lib)]
    internal static partial FrameHandle molap_read_parquet(byte* bytes, long length);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_read_parquet_file(string path);

    // Building
    [LibraryImport(Lib)] internal static partial IntPtr molap_builder_new(int rows);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_builder_add_f64(IntPtr b, string name, double* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_builder_add_i32(IntPtr b, string name, int* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_builder_add_i64(IntPtr b, string name, long* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_builder_add_bool(IntPtr b, string name, byte* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_builder_add_str(IntPtr b, string name, string?[] values);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_builder_add_date(IntPtr b, string name, int* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_builder_add_datetime(IntPtr b, string name, long* values, byte* validity);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_builder_finish(IntPtr b);
    [LibraryImport(Lib)] internal static partial void molap_builder_free(IntPtr b);

    // Shape and columns
    [LibraryImport(Lib)] internal static partial long molap_height(FrameHandle frame);
    [LibraryImport(Lib)] internal static partial int molap_width(FrameHandle frame);
    [LibraryImport(Lib)] internal static partial IntPtr molap_column_name(FrameHandle frame, int index);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial IntPtr molap_column_type(FrameHandle frame, string name);

    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_column_f64(FrameHandle frame, string name, double* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_column_i32(FrameHandle frame, string name, int* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_column_i64(FrameHandle frame, string name, long* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_column_bool(FrameHandle frame, string name, byte* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_column_date(FrameHandle frame, string name, int* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_column_datetime(FrameHandle frame, string name, long* values, byte* validity);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial IntPtr molap_column_str(FrameHandle frame, string name, long* offsets, byte* validity);

    // Rows
    [LibraryImport(Lib)] internal static partial FrameHandle molap_head(FrameHandle frame, long n);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_tail(FrameHandle frame, long n);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_slice(FrameHandle frame, long offset, long length);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_filter(FrameHandle frame, string expression);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_sort(FrameHandle frame, string[] names, byte[]? descending, int count);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_unique(FrameHandle frame, string[] names, int count);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_drop_nulls(FrameHandle frame, string[] names, int count);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_fill_null_f64(FrameHandle frame, string name, double value);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_fill_null_i64(FrameHandle frame, string name, long value);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_fill_null_bool(FrameHandle frame, string name, byte value);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_fill_null_str(FrameHandle frame, string name, string value);

    // Columns
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_select(FrameHandle frame, string[] names, int count);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_drop(FrameHandle frame, string[] names, int count);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_rename(FrameHandle frame, string from, string to);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_with_column(FrameHandle frame, string name, string expression);

    // Groups, joins, reshaping
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_group_by(FrameHandle frame, string[] keys, int keyCount, string[] aggregations, int aggregationCount);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_join(FrameHandle frame, FrameHandle other, string[] leftOn, string[]? rightOn, int count, string? how, string? suffix);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_concat(IntPtr* frames, int count);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_pivot(FrameHandle frame, string[] index, int indexCount, string columns, string values, string? aggregate);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_melt(FrameHandle frame, string[] ids, int idCount, string[] values, int valueCount, string variableName, string valueName);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_value_counts(FrameHandle frame, string name);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_describe(FrameHandle frame);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_collect(FrameHandle frame);

    // Output
    [LibraryImport(Lib)] internal static partial IntPtr molap_to_text(FrameHandle frame, int maxRows);
    [LibraryImport(Lib)] internal static partial IntPtr molap_to_csv(FrameHandle frame);
    [LibraryImport(Lib)] internal static partial IntPtr molap_to_json(FrameHandle frame);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_write_csv_file(FrameHandle frame, string path);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_write_parquet_file(FrameHandle frame, string path);
    [LibraryImport(Lib)] internal static partial IntPtr molap_to_parquet(FrameHandle frame, long* length);

    // SQL
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_sql(FrameHandle frame, string query);
    [LibraryImport(Lib)] internal static partial ContextHandle molap_context_new();
    [LibraryImport(Lib)] internal static partial void molap_context_free(IntPtr context);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_context_register(ContextHandle context, string name, FrameHandle frame);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial int molap_context_unregister(ContextHandle context, string name);
    [LibraryImport(Lib)] internal static partial IntPtr molap_context_tables(ContextHandle context);
    [LibraryImport(Lib, StringMarshalling = StringMarshalling.Utf8)]
    internal static partial FrameHandle molap_context_execute(ContextHandle context, string query);

    /// <summary>The message of the last error on this thread.</summary>
    internal static string LastError() => Marshal.PtrToStringUTF8(molap_last_error()) ?? "unknown error in MOLAP";

    /// <summary>A string returned by the library, released.</summary>
    internal static string TakeString(IntPtr s)
    {
        if (s == IntPtr.Zero) throw new MolapException(LastError());
        try { return Marshal.PtrToStringUTF8(s) ?? ""; }
        finally { molap_string_free(s); }
    }

    internal static void Check(int status)
    {
        if (status != 0) throw new MolapException(LastError());
    }

    internal static FrameHandle Check(FrameHandle h)
    {
        if (!h.IsInvalid) return h;
        var message = LastError();
        h.Dispose();
        throw new MolapException(message);
    }
}
