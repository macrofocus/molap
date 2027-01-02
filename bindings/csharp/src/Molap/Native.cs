// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0
using System.Diagnostics.CodeAnalysis;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.Marshalling;
using System.Text;

namespace Molap;

/// <summary>A handle to a frame of the C library, released with <c>molap_free</c>.</summary>
internal sealed class FrameHandle : SafeHandle
{
    private long _pressure;

    public FrameHandle() : base(IntPtr.Zero, ownsHandle: true) { }

    public override bool IsInvalid => handle == IntPtr.Zero;

    /// <summary>
    /// Tells the garbage collector of the bytes the frame holds outside its heap: it sees a few dozen of them, and would
    /// not run, nor release the frames that nobody disposed, before the memory is full.
    /// </summary>
    internal void AddPressure(long bytes)
    {
        if (bytes <= 0) return;
        _pressure = bytes;
        GC.AddMemoryPressure(bytes);
    }

    protected override bool ReleaseHandle()
    {
        Native.molap_free(handle);
        if (_pressure > 0) GC.RemoveMemoryPressure(_pressure);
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

/// <summary>
/// Strings given to the C library, as UTF-8. One with the character NUL would end there (half an expression, half a
/// file), and half a surrogate pair would be another character: both are refused.
/// </summary>
[CustomMarshaller(typeof(string), MarshalMode.ManagedToUnmanagedIn, typeof(Utf8))]
[CustomMarshaller(typeof(string), MarshalMode.ElementIn, typeof(Utf8))]
internal static unsafe class Utf8
{
    private static readonly UTF8Encoding Strict = new(encoderShouldEmitUTF8Identifier: false, throwOnInvalidBytes: true);

    public static byte* ConvertToUnmanaged(string? text)
    {
        if (text == null) return null;
        if (text.Contains('\0')) throw new ArgumentException("Text with the character NUL, which the C library cannot take");
        var size = Strict.GetByteCount(text); // throws for half a surrogate pair
        var bytes = (byte*)Marshal.AllocCoTaskMem(checked(size + 1));
        Strict.GetBytes(text, new Span<byte>(bytes, size));
        bytes[size] = 0;
        return bytes;
    }

    // asked for by the generator of the marshalling of arrays, not used
    public static string? ConvertToManaged(byte* bytes) => Marshal.PtrToStringUTF8((IntPtr)bytes);

    public static void Free(byte* bytes) => Marshal.FreeCoTaskMem((IntPtr)bytes);
}

/// <summary>The functions of molap.h, with LibraryImport (marshalling generated at compile time).</summary>
internal static unsafe partial class Native
{
    /// <summary>With "lib" on Windows too, where molap.dll and the assembly Molap.dll would be one file.</summary>
    private const string Lib = "libmolap";

    /// <summary>
    /// The library named by MOLAP_LIB, else the one of the package, else the one built in the repository. Only files at
    /// these places are loaded: the search of the system ends in the current directory on macOS and Windows, where a
    /// library left by somebody else would be run.
    /// </summary>
    static Native()
    {
        NativeLibrary.SetDllImportResolver(typeof(Native).Assembly, Resolve);
    }

    private static IntPtr Resolve(string name, Assembly assembly, DllImportSearchPath? searchPath)
    {
        if (name != Lib) return IntPtr.Zero;
        var env = Environment.GetEnvironmentVariable("MOLAP_LIB");
        if (!string.IsNullOrEmpty(env)) return Load(env);
        if (ForThisProcess() is var (rid, file, built))
        {
            var packaged = PackageFolders(assembly, rid).Select(folder => Path.Combine(folder, file)).FirstOrDefault(File.Exists);
            if (packaged != null) return NativeLibrary.Load(packaged);
            if (RepositoryLibraryPath(built) is { } path) return Load(path);
        }
        throw new DllNotFoundException(
            $"Molap: no libmolap for {RuntimeInformation.RuntimeIdentifier}. The package has it for osx-arm64, linux-x64, linux-arm64 and win-x64; MOLAP_LIB gives the path of another");
    }

    private static IntPtr Load(string path)
    {
        var handle = NativeLibrary.Load(path);
        LoadedPath = path;
        return handle;
    }

    /// <summary>The library loaded, where it is not the one of the package.</summary>
    internal static string? LoadedPath { get; private set; }

    /// <summary>
    /// The library for this process (an x64 one may run on arm64): its runtime and its name in the package, and the file
    /// that the repository builds, relative to its root. Null where there is none.
    /// </summary>
    private static (string Rid, string File, string Built)? ForThisProcess()
    {
        // musl loads a library of glibc, which may then hang in a computation
        var runtime = RuntimeInformation.RuntimeIdentifier;
        if (runtime.Contains("musl") || runtime.StartsWith("alpine")) return null;
        var arm = RuntimeInformation.ProcessArchitecture == Architecture.Arm64;
        var x64 = RuntimeInformation.ProcessArchitecture == Architecture.X64;
        if (OperatingSystem.IsMacOS() && arm) return ("osx-arm64", "libmolap.dylib", "api/build/bin/macosArm64/releaseShared/libmolap.dylib");
        if (OperatingSystem.IsLinux() && x64) return ("linux-x64", "libmolap.so", "api/build/bin/linuxX64/releaseShared/libmolap.so");
        if (OperatingSystem.IsLinux() && arm) return ("linux-arm64", "libmolap.so", "api/build/bin/linuxArm64/releaseShared/libmolap.so");
        if (OperatingSystem.IsWindows() && x64) return ("win-x64", "libmolap.dll", "api/build/bin/mingwX64/releaseShared/molap.dll");
        return null;
    }

    /// <summary>
    /// The folders where the library of the package may be: those the .NET host gives (runtimes/&lt;rid&gt;/native of the
    /// application, or where a single file is extracted), that of the application (native AOT has no host), and those
    /// around the assembly, which a plugin loads from its own folder and F# Interactive from that of the package.
    /// </summary>
    [UnconditionalSuppressMessage("SingleFile", "IL3000", Justification = "Empty in a single file, which has the other folders")]
    private static IEnumerable<string> PackageFolders(Assembly assembly, string rid)
    {
        var host = AppContext.GetData("NATIVE_DLL_SEARCH_DIRECTORIES") as string ?? "";
        foreach (var folder in host.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries)) yield return folder;
        yield return AppContext.BaseDirectory;
        if (Path.GetDirectoryName(assembly.Location) is not { Length: > 0 } beside) yield break;
        yield return beside;
        yield return Path.Combine(beside, "runtimes", rid, "native");
        yield return Path.Combine(beside, "..", "..", "runtimes", rid, "native"); // from lib/net10.0 of the package
    }

    /// <summary>
    /// The library built in the repository (the file above the folder of the application), for the tests and the
    /// examples of the repository, else null.
    /// </summary>
    private static string? RepositoryLibraryPath(string built)
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir != null; dir = dir.Parent)
        {
            var candidate = Path.Combine(dir.FullName, built);
            if (File.Exists(candidate)) return candidate;
        }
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
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_read_csv(string text, byte delimiter);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_read_csv_file(string path, byte delimiter);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_read_json(string text);
    [LibraryImport(Lib)]
    internal static partial FrameHandle molap_read_parquet(byte* bytes, long length);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_read_parquet_file(string path);

    // Building
    [LibraryImport(Lib)] internal static partial IntPtr molap_builder_new(int rows);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_builder_add_f64(IntPtr b, string name, double* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_builder_add_i32(IntPtr b, string name, int* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_builder_add_i64(IntPtr b, string name, long* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_builder_add_bool(IntPtr b, string name, byte* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_builder_add_str(IntPtr b, string name, string?[] values);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_builder_add_date(IntPtr b, string name, int* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_builder_add_datetime(IntPtr b, string name, long* values, byte* validity);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_builder_finish(IntPtr b);
    [LibraryImport(Lib)] internal static partial void molap_builder_free(IntPtr b);

    // Shape and columns
    [LibraryImport(Lib)] internal static partial long molap_height(FrameHandle frame);
    [LibraryImport(Lib)] internal static partial int molap_width(FrameHandle frame);
    [LibraryImport(Lib)] internal static partial IntPtr molap_column_name(FrameHandle frame, int index);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial IntPtr molap_column_type(FrameHandle frame, string name);

    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_column_f64(FrameHandle frame, string name, double* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_column_i32(FrameHandle frame, string name, int* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_column_i64(FrameHandle frame, string name, long* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_column_bool(FrameHandle frame, string name, byte* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_column_date(FrameHandle frame, string name, int* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_column_datetime(FrameHandle frame, string name, long* values, byte* validity);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial IntPtr molap_column_str(FrameHandle frame, string name, long* offsets, byte* validity);

    // Rows
    [LibraryImport(Lib)] internal static partial FrameHandle molap_head(FrameHandle frame, long n);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_tail(FrameHandle frame, long n);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_slice(FrameHandle frame, long offset, long length);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_filter(FrameHandle frame, string expression);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_sort(FrameHandle frame, string[] names, byte[]? descending, int count);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_unique(FrameHandle frame, string[] names, int count);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_drop_nulls(FrameHandle frame, string[] names, int count);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_fill_null_f64(FrameHandle frame, string name, double value);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_fill_null_i64(FrameHandle frame, string name, long value);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_fill_null_bool(FrameHandle frame, string name, byte value);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_fill_null_str(FrameHandle frame, string name, string value);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_fill_null_date(FrameHandle frame, string name, int epochDays);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_fill_null_datetime(FrameHandle frame, string name, long epochMicros);

    // Columns
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_select(FrameHandle frame, string[] names, int count);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_drop(FrameHandle frame, string[] names, int count);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_rename(FrameHandle frame, string from, string to);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_with_column(FrameHandle frame, string name, string expression);

    // Groups, joins, reshaping
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_group_by(FrameHandle frame, string[] keys, int keyCount, string[] aggregations, int aggregationCount);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_join(FrameHandle frame, FrameHandle other, string[] leftOn, string[]? rightOn, int count, string? how, string? suffix);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_concat(IntPtr* frames, int count);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_pivot(FrameHandle frame, string[] index, int indexCount, string columns, string values, string? aggregate);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_melt(FrameHandle frame, string[] ids, int idCount, string[] values, int valueCount, string variableName, string valueName);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_value_counts(FrameHandle frame, string name);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_describe(FrameHandle frame);
    [LibraryImport(Lib)] internal static partial FrameHandle molap_collect(FrameHandle frame);

    // Output
    [LibraryImport(Lib)] internal static partial IntPtr molap_to_text(FrameHandle frame, int maxRows);
    [LibraryImport(Lib)] internal static partial IntPtr molap_to_csv(FrameHandle frame);
    [LibraryImport(Lib)] internal static partial IntPtr molap_to_json(FrameHandle frame);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_write_csv_file(FrameHandle frame, string path);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_write_parquet_file(FrameHandle frame, string path);
    [LibraryImport(Lib)] internal static partial IntPtr molap_to_parquet(FrameHandle frame, long* length);

    // SQL
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial FrameHandle molap_sql(FrameHandle frame, string query);
    [LibraryImport(Lib)] internal static partial ContextHandle molap_context_new();
    [LibraryImport(Lib)] internal static partial void molap_context_free(IntPtr context);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_context_register(ContextHandle context, string name, FrameHandle frame);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
    internal static partial int molap_context_unregister(ContextHandle context, string name);
    [LibraryImport(Lib)] internal static partial IntPtr molap_context_tables(ContextHandle context);
    [LibraryImport(Lib, StringMarshallingCustomType = typeof(Utf8))]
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

    /// <summary>A number of rows or columns, -1 being an error.</summary>
    internal static long CheckCount(long count) => count >= 0 ? count : throw new MolapException(LastError());

    internal static FrameHandle Check(FrameHandle h)
    {
        if (!h.IsInvalid) return h;
        var message = LastError();
        h.Dispose();
        throw new MolapException(message);
    }
}
