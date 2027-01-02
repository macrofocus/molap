// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Text;

namespace Molap;

/// <summary>An error reported by MOLAP: an unknown column, an expression that does not parse, a file not found…</summary>
public class MolapException : Exception
{
    /// <summary>An error with the message of MOLAP.</summary>
    public MolapException(string message) : base(message) { }
}

/// <summary>
/// A data frame of MOLAP: columns named by strings, rows by their position. Every operation returns a new frame and
/// leaves this one as it was (a view where MOLAP has one: filters, sorts and computed columns are not copied; a frame
/// stays valid after the frame it was derived from is disposed). Expressions are in MOLAP's language:
/// <c>"price > 100 AND city = 'Zurich'"</c>, <c>"price * quantity"</c>, <c>"IF units >= 5 THEN 'large' ELSE 'small'"</c>.
/// Dispose a frame to release its memory at once; the finalizer releases it otherwise.
/// </summary>
public sealed class DataFrame : IDisposable
{
    internal readonly FrameHandle Handle;

    internal DataFrame(FrameHandle handle) => Handle = Native.Check(handle);

    /// <summary>
    /// A frame that holds its values, rather than a view on those of another: their size is told to the garbage
    /// collector. The result of an SQL query may be a view, for which this is too much; a collection too many costs less
    /// than results that pile up.
    /// </summary>
    internal static DataFrame Holding(FrameHandle handle)
    {
        var frame = new DataFrame(handle);
        frame.Handle.AddPressure(frame.Height * frame.Width * sizeof(double));
        return frame;
    }

    /// <summary>The version of MOLAP's C library.</summary>
    public static string Version => Native.TakeString(Native.molap_version());

    /// <summary>The path of the native library in use where MOLAP_LIB gives it (or the one built in MOLAP's repository), null for the one of the package.</summary>
    public static string? LibraryPath
    {
        get
        {
            _ = Version; // loads the library
            return Native.LoadedPath;
        }
    }

    /// <summary>Releases the frame (frames derived from it stay valid).</summary>
    public void Dispose() => Handle.Dispose();

    /// <summary>Another handle on the same frame (frames never change), disposed on its own.</summary>
    public DataFrame Clone() => new(Native.molap_clone(Handle));

    // ---- reading -------------------------------------------------------------------------------------------------

    /// <summary>A CSV file, its first line the names of the columns, the types inferred.</summary>
    public static DataFrame ReadCsv(string path, char delimiter = ',') =>
        Holding(Native.molap_read_csv_file(path, Delimiter(delimiter)));

    /// <summary>CSV text, its first line the names of the columns, the types inferred.</summary>
    public static DataFrame FromCsvText(string text, char delimiter = ',') =>
        Holding(Native.molap_read_csv(text, Delimiter(delimiter)));

    /// <summary>The C library takes one byte, and reads one beyond ASCII as another character.</summary>
    private static byte Delimiter(char delimiter) => char.IsAscii(delimiter)
        ? (byte)delimiter
        : throw new ArgumentException($"The delimiter must be an ASCII character, not '{delimiter}'", nameof(delimiter));

    /// <summary>A JSON array of objects (nested objects as <c>a.b</c> columns).</summary>
    public static DataFrame FromJson(string text) => Holding(Native.molap_read_json(text));

    /// <summary>A Parquet file.</summary>
    public static DataFrame ReadParquet(string path) => Holding(Native.molap_read_parquet_file(path));

    /// <summary>The bytes of a Parquet file.</summary>
    public static unsafe DataFrame FromParquet(byte[] bytes)
    {
        fixed (byte* p = bytes) return Holding(Native.molap_read_parquet(p, bytes.LongLength));
    }

    /// <summary>
    /// A frame of the columns, each a name and an array of <c>double</c>, <c>double?</c>, <c>int</c>, <c>int?</c>,
    /// <c>long</c>, <c>long?</c>, <c>bool</c>, <c>bool?</c>, <c>string?</c>, <c>DateOnly</c>, <c>DateOnly?</c>,
    /// <c>DateTime</c> or <c>DateTime?</c> (all of the same length).
    /// </summary>
    public static DataFrame FromColumns(params (string Name, Array Values)[] columns)
    {
        var builder = new DataFrameBuilder();
        foreach (var (name, values) in columns) builder.Add(name, values);
        return builder.Build();
    }

    // ---- shape and columns ---------------------------------------------------------------------------------------

    /// <summary>The number of rows.</summary>
    public long Height => Native.CheckCount(Native.molap_height(Handle));

    /// <summary>The number of columns.</summary>
    public int Width => (int)Native.CheckCount(Native.molap_width(Handle));

    /// <summary>The names of the columns, in order.</summary>
    public string[] Columns
    {
        get
        {
            var names = new string[Width];
            for (var i = 0; i < names.Length; i++) names[i] = Native.TakeString(Native.molap_column_name(Handle, i));
            return names;
        }
    }

    /// <summary>The types of the columns, in order: <c>f64</c>, <c>i32</c>, <c>i64</c>, <c>bool</c>, <c>str</c>, <c>date</c>…</summary>
    public string[] DTypes => Columns.Select(DType).ToArray();

    /// <summary>The type of the column: <c>f64</c>, <c>i32</c>, <c>i64</c>, <c>bool</c>, <c>str</c>, <c>date</c>…</summary>
    public string DType(string column) => Native.TakeString(Native.molap_column_type(Handle, column));

    /// <summary>The shape: (rows, columns).</summary>
    public (long Rows, int Columns) Shape => (Height, Width);

    // ---- values --------------------------------------------------------------------------------------------------

    private int Rows => checked((int)Height);

    /// <summary>The values of the column as doubles, null where missing.</summary>
    public unsafe double?[] GetDoubles(string column)
    {
        var n = Rows;
        var values = new double[Math.Max(n, 1)];
        var valid = new byte[Math.Max(n, 1)];
        fixed (double* v = values) fixed (byte* m = valid) Native.Check(Native.molap_column_f64(Handle, column, v, m));
        var result = new double?[n];
        for (var i = 0; i < n; i++) result[i] = valid[i] != 0 ? values[i] : null;
        return result;
    }

    /// <summary>The values of the column as an array of doubles, NaN where missing: the fastest way out.</summary>
    public unsafe double[] GetDoubleArray(string column)
    {
        var values = new double[Rows];
        fixed (double* v = values.Length == 0 ? new double[1] : values) Native.Check(Native.molap_column_f64(Handle, column, v, null));
        return values;
    }

    /// <summary>The values of the column as 32-bit integers, null where missing.</summary>
    public unsafe int?[] GetInts(string column)
    {
        var n = Rows;
        var values = new int[Math.Max(n, 1)];
        var valid = new byte[Math.Max(n, 1)];
        fixed (int* v = values) fixed (byte* m = valid) Native.Check(Native.molap_column_i32(Handle, column, v, m));
        var result = new int?[n];
        for (var i = 0; i < n; i++) result[i] = valid[i] != 0 ? values[i] : null;
        return result;
    }

    /// <summary>The values of the column as 64-bit integers, null where missing.</summary>
    public unsafe long?[] GetLongs(string column)
    {
        var n = Rows;
        var values = new long[Math.Max(n, 1)];
        var valid = new byte[Math.Max(n, 1)];
        fixed (long* v = values) fixed (byte* m = valid) Native.Check(Native.molap_column_i64(Handle, column, v, m));
        var result = new long?[n];
        for (var i = 0; i < n; i++) result[i] = valid[i] != 0 ? values[i] : null;
        return result;
    }

    /// <summary>The values of the column as booleans, null where missing.</summary>
    public unsafe bool?[] GetBools(string column)
    {
        var n = Rows;
        var values = new byte[Math.Max(n, 1)];
        var valid = new byte[Math.Max(n, 1)];
        fixed (byte* v = values) fixed (byte* m = valid) Native.Check(Native.molap_column_bool(Handle, column, v, m));
        var result = new bool?[n];
        for (var i = 0; i < n; i++) result[i] = valid[i] != 0 ? values[i] != 0 : null;
        return result;
    }

    /// <summary>The values of the column as text, null where missing.</summary>
    public unsafe string?[] GetStrings(string column)
    {
        var n = Rows;
        var offsets = new long[n + 1];
        var valid = new byte[Math.Max(n, 1)];
        IntPtr buffer;
        fixed (long* o = offsets) fixed (byte* m = valid) buffer = Native.molap_column_str(Handle, column, o, m);
        if (buffer == IntPtr.Zero) throw new MolapException(Native.LastError());
        try
        {
            var bytes = (byte*)buffer;
            var result = new string?[n];
            for (var i = 0; i < n; i++)
            {
                if (valid[i] == 0) continue;
                result[i] = Encoding.UTF8.GetString(bytes + offsets[i], checked((int)(offsets[i + 1] - offsets[i])));
            }
            return result;
        }
        finally
        {
            Native.molap_string_free(buffer);
        }
    }

    /// <summary>The values of a column of dates as <see cref="DateOnly"/>, null where missing.</summary>
    public unsafe DateOnly?[] GetDates(string column)
    {
        var n = Rows;
        var values = new int[Math.Max(n, 1)];
        var valid = new byte[Math.Max(n, 1)];
        fixed (int* v = values) fixed (byte* m = valid) Native.Check(Native.molap_column_date(Handle, column, v, m));
        var result = new DateOnly?[n];
        for (var i = 0; i < n; i++) result[i] = valid[i] != 0 ? Dates.FromDays(values[i]) : null;
        return result;
    }

    /// <summary>
    /// The values of a column of date-times (or dates, at midnight) as <see cref="DateTime"/>, null where missing:
    /// of Kind Unspecified for a <c>datetime</c> or a <c>date</c> (no time zone), Utc for an <c>instant</c>.
    /// </summary>
    public unsafe DateTime?[] GetDateTimes(string column)
    {
        var kind = DType(column) == "instant" ? DateTimeKind.Utc : DateTimeKind.Unspecified;
        var n = Rows;
        var values = new long[Math.Max(n, 1)];
        var valid = new byte[Math.Max(n, 1)];
        fixed (long* v = values) fixed (byte* m = valid) Native.Check(Native.molap_column_datetime(Handle, column, v, m));
        var result = new DateTime?[n];
        for (var i = 0; i < n; i++) result[i] = valid[i] != 0 ? Dates.FromMicros(values[i], kind) : null;
        return result;
    }

    /// <summary>
    /// The values of the column, boxed after its type: double, int, long, bool, DateOnly (<c>date</c>), DateTime
    /// (<c>datetime</c>, <c>instant</c>) or string (null where missing).
    /// </summary>
    public object?[] GetColumn(string column) => DType(column) switch
    {
        "date" => GetDates(column).Select(v => (object?)v).ToArray(),
        "datetime" or "instant" => GetDateTimes(column).Select(v => (object?)v).ToArray(),
        "f64" or "f32" => GetDoubles(column).Select(v => (object?)v).ToArray(),
        "i32" or "i16" or "i8" => GetInts(column).Select(v => (object?)v).ToArray(),
        "i64" => GetLongs(column).Select(v => (object?)v).ToArray(),
        "bool" => GetBools(column).Select(v => (object?)v).ToArray(),
        _ => GetStrings(column).Select(v => (object?)v).ToArray(),
    };

    // ---- rows ----------------------------------------------------------------------------------------------------

    /// <summary>The first n rows (all of them if there are fewer).</summary>
    public DataFrame Head(long n = 5) => new(Native.molap_head(Handle, NotNegative(n)));

    /// <summary>The last n rows (all of them if there are fewer).</summary>
    public DataFrame Tail(long n = 5) => new(Native.molap_tail(Handle, NotNegative(n)));

    /// <summary>The rows from offset, at most length of them.</summary>
    public DataFrame Slice(long offset, long length) =>
        new(Native.molap_slice(Handle, NotNegative(offset), NotNegative(length)));

    // the C library makes a frame of -1 rows, or of a row of nulls before the first, of a negative number
    private static long NotNegative(long n, [CallerArgumentExpression(nameof(n))] string? name = null)
    {
        ArgumentOutOfRangeException.ThrowIfNegative(n, name);
        return n;
    }

    /// <summary>The rows for which the expression is true: <c>"price > 100 AND city = 'Zurich'"</c>.</summary>
    public DataFrame Filter(string expression) => new(Native.molap_filter(Handle, expression));

    /// <summary>The rows sorted by the columns, ascending (stable).</summary>
    public DataFrame Sort(params string[] columns) => new(Native.molap_sort(Handle, columns, null, columns.Length));

    /// <summary>The rows sorted by the column, descending if said so.</summary>
    public DataFrame Sort(string column, bool descending) => Sort([column], [descending]);

    /// <summary>The rows sorted by the columns, each descending where descending says so.</summary>
    public DataFrame Sort(string[] columns, bool[] descending)
    {
        if (columns.Length != descending.Length) throw new ArgumentException("One direction per column", nameof(descending));
        return new(Native.molap_sort(Handle, columns, descending.Select(d => d ? (byte)1 : (byte)0).ToArray(), columns.Length));
    }

    /// <summary>The rows sorted by the columns, descending.</summary>
    public DataFrame SortDescending(params string[] columns) => Sort(columns, columns.Select(_ => true).ToArray());

    /// <summary>The rows with distinct values of the columns (of all columns if none), the first of each.</summary>
    public DataFrame Unique(params string[] columns) => new(Native.molap_unique(Handle, columns, columns.Length));

    /// <summary>The rows with no null in the columns (in any column if none).</summary>
    public DataFrame DropNulls(params string[] columns) => new(Native.molap_drop_nulls(Handle, columns, columns.Length));

    /// <summary>
    /// The nulls of the column replaced by the number, of the class of the column: 2.0 fills a column of integers with
    /// 2, 2.5 is refused there.
    /// </summary>
    public DataFrame FillNull(string column, double value) => new(Native.molap_fill_null_f64(Handle, column, value));

    /// <summary>The nulls of the column replaced by the integer (an <c>int</c> too), of the class of the column.</summary>
    public DataFrame FillNull(string column, long value) => new(Native.molap_fill_null_i64(Handle, column, value));

    /// <summary>As with a <c>long</c>: without this one, C# would take the <c>ulong</c> for a <c>double</c>, rounded.</summary>
    public DataFrame FillNull(string column, ulong value) =>
        value <= long.MaxValue ? FillNull(column, (long)value) : FillNull(column, (double)value);

    /// <summary>The nulls of a column of booleans replaced by the value.</summary>
    public DataFrame FillNull(string column, bool value) => new(Native.molap_fill_null_bool(Handle, column, value ? (byte)1 : (byte)0));

    /// <summary>The nulls of the column replaced by the text.</summary>
    public DataFrame FillNull(string column, string value) => new(Native.molap_fill_null_str(Handle, column, value));

    /// <summary>The nulls of a column of type <c>date</c> replaced by the date.</summary>
    public DataFrame FillNull(string column, DateOnly value) => new(Native.molap_fill_null_date(Handle, column, Dates.ToDays(value)));

    /// <summary>The nulls of a column of type <c>datetime</c> replaced by the date and time as written, whatever its Kind.</summary>
    public DataFrame FillNull(string column, DateTime value) => new(Native.molap_fill_null_datetime(Handle, column, Dates.ToMicros(value)));

    // ---- columns -------------------------------------------------------------------------------------------------

    /// <summary>The columns named, in that order.</summary>
    public DataFrame Select(params string[] columns) => new(Native.molap_select(Handle, columns, columns.Length));

    /// <summary>All columns but those named.</summary>
    public DataFrame Drop(params string[] columns) => new(Native.molap_drop(Handle, columns, columns.Length));

    /// <summary>The column renamed.</summary>
    public DataFrame Rename(string from, string to) => new(Native.molap_rename(Handle, from, to));

    /// <summary>
    /// The frame with a column computed by the expression (<c>"price * quantity"</c>), replacing one of that name. Each
    /// derived frame reads the one it comes from: compute a chain of several hundred of them (columns added in a loop)
    /// with <see cref="Collect"/> in between, or it exhausts the stack, which ends the process.
    /// </summary>
    public DataFrame WithColumn(string name, string expression) => new(Native.molap_with_column(Handle, name, expression));

    // ---- groups, joins, reshaping, statistics --------------------------------------------------------------------

    /// <summary>The rows grouped by the values of the keys: aggregate them with <see cref="Molap.GroupBy.Agg"/>.</summary>
    public GroupBy GroupBy(params string[] keys) => new(this, keys);

    /// <summary>
    /// The rows joined with those of other whose values of the columns on are equal; how is <c>inner</c>, <c>left</c>,
    /// <c>right</c>, <c>full</c>, <c>semi</c> or <c>anti</c>. A column of other with the name of one of this frame
    /// gets the suffix.
    /// </summary>
    public DataFrame Join(DataFrame other, string on, string how = "inner", string suffix = "_right") =>
        Join(other, [on], how, suffix);

    /// <inheritdoc cref="Join(DataFrame, string, string, string)"/>
    public DataFrame Join(DataFrame other, string[] on, string how = "inner", string suffix = "_right") =>
        new(Native.molap_join(Handle, other.Handle, on, null, on.Length, how, suffix));

    /// <summary>As <see cref="Join(DataFrame, string, string, string)"/>, the columns leftOn of this frame matched with rightOn of other.</summary>
    public DataFrame Join(DataFrame other, string[] leftOn, string[] rightOn, string how = "inner", string suffix = "_right")
    {
        if (leftOn.Length != rightOn.Length) throw new ArgumentException("leftOn and rightOn must name as many columns", nameof(rightOn));
        return new(Native.molap_join(Handle, other.Handle, leftOn, rightOn, leftOn.Length, how, suffix));
    }

    /// <summary>The rows of the frames one after the other (the columns of all of them, null where a frame lacks one).</summary>
    public static unsafe DataFrame Concat(params DataFrame[] frames)
    {
        if (frames.Length == 0) throw new ArgumentException("At least one frame", nameof(frames));
        var handles = new IntPtr[frames.Length];
        var added = new bool[frames.Length];
        try
        {
            for (var i = 0; i < frames.Length; i++)
            {
                frames[i].Handle.DangerousAddRef(ref added[i]);
                handles[i] = frames[i].Handle.DangerousGetHandle();
            }
            fixed (IntPtr* p = handles) return new(Native.molap_concat(p, frames.Length));
        }
        finally
        {
            for (var i = 0; i < frames.Length; i++) if (added[i]) frames[i].Handle.DangerousRelease();
        }
    }

    /// <summary>
    /// A row per distinct value of the index columns and a column per distinct value of the column columns, the values
    /// of the column values aggregated by aggregate (<c>sum</c>, <c>mean</c>, <c>min</c>, <c>max</c>, <c>first</c>, <c>count</c>).
    /// </summary>
    public DataFrame Pivot(string[] index, string columns, string values, string aggregate = "sum") =>
        Holding(Native.molap_pivot(Handle, index, index.Length, columns, values, aggregate));

    /// <inheritdoc cref="Pivot(string[], string, string, string)"/>
    public DataFrame Pivot(string index, string columns, string values, string aggregate = "sum") =>
        Pivot([index], columns, values, aggregate);

    /// <summary>
    /// The value columns (all those not in idColumns if none) gathered into two columns, variableName (the name of the
    /// column) and valueName (its value): a row per row and column.
    /// </summary>
    public DataFrame Melt(string[] idColumns, string[]? valueColumns = null, string variableName = "variable", string valueName = "value")
    {
        valueColumns ??= [];
        return Holding(Native.molap_melt(Handle, idColumns, idColumns.Length, valueColumns, valueColumns.Length, variableName, valueName));
    }

    /// <summary>Each distinct value of the column with its number of rows (column <c>count</c>), the most frequent first.</summary>
    public DataFrame ValueCounts(string column) => Holding(Native.molap_value_counts(Handle, column));

    /// <summary>A row per column: its type, count, nulls, mean, standard deviation, minimum, quartiles and maximum.</summary>
    public DataFrame Describe() => Holding(Native.molap_describe(Handle));

    /// <summary>A copy held in columns: the view computed once, independent of its source.</summary>
    public DataFrame Collect() => Holding(Native.molap_collect(Handle));

    // ---- SQL -----------------------------------------------------------------------------------------------------

    /// <summary>
    /// The result of an SQL query on this frame, the table <c>self</c>:
    /// <c>sales.Sql("SELECT city, SUM(units) AS units FROM self GROUP BY city")</c>. Several frames are queried
    /// together through a <see cref="SqlContext"/>.
    /// </summary>
    public DataFrame Sql(string query) => Holding(Native.molap_sql(Handle, query));

    // ---- output --------------------------------------------------------------------------------------------------

    /// <summary>The frame as a table of text, at most maxRows rows.</summary>
    public string ToText(int maxRows = 10) => Native.TakeString(Native.molap_to_text(Handle, maxRows));

    /// <summary>The frame as a table of text (its shape, the names and types of its columns, the first rows).</summary>
    public override string ToString() => Handle.IsClosed ? "DataFrame (disposed)" : ToText();

    /// <summary>The frame as CSV text.</summary>
    public string ToCsv() => Native.TakeString(Native.molap_to_csv(Handle));

    /// <summary>The frame as a JSON array of objects.</summary>
    public string ToJson() => Native.TakeString(Native.molap_to_json(Handle));

    /// <summary>The frame written as a CSV file.</summary>
    public void WriteCsv(string path) => Native.Check(Native.molap_write_csv_file(Handle, path));

    /// <summary>The frame written as a Parquet file.</summary>
    public void WriteParquet(string path) => Native.Check(Native.molap_write_parquet_file(Handle, path));

    /// <summary>The frame as the bytes of a Parquet file.</summary>
    public unsafe byte[] ToParquet()
    {
        long length;
        var p = Native.molap_to_parquet(Handle, &length);
        if (p == IntPtr.Zero) throw new MolapException(Native.LastError());
        try
        {
            var bytes = new byte[length];
            Marshal.Copy(p, bytes, 0, checked((int)length));
            return bytes;
        }
        finally
        {
            Native.molap_bytes_free(p);
        }
    }
}

/// <summary>The rows of a frame grouped by the values of keys.</summary>
public sealed class GroupBy
{
    private readonly DataFrame _frame;
    private readonly string[] _keys;

    internal GroupBy(DataFrame frame, string[] keys)
    {
        _frame = frame;
        _keys = keys;
    }

    /// <summary>
    /// A row per group with the aggregations, each <c>"function(column)"</c> or <c>"function(column) as name"</c>: sum,
    /// mean, min, max, median, std, var, first, count (<c>"count()"</c>), n_unique and <c>"quantile(column, 0.9)"</c>.
    /// </summary>
    public DataFrame Agg(params string[] aggregations) =>
        DataFrame.Holding(Native.molap_group_by(_frame.Handle, _keys, _keys.Length, aggregations, aggregations.Length));

    /// <summary>A row per group with its number of rows, in a column <c>count</c>.</summary>
    public DataFrame Count() => Agg("count()");

    /// <summary>A row per group with the sum of each column named.</summary>
    public DataFrame Sum(params string[] columns) => Agg(Written("sum", columns));

    /// <summary>A row per group with the mean of each column named.</summary>
    public DataFrame Mean(params string[] columns) => Agg(Written("mean", columns));

    /// <summary>
    /// The function of each column, which is in brackets but where the frame has a column of that very name: "[x]"
    /// beside "x".
    /// </summary>
    private string[] Written(string function, string[] columns)
    {
        var names = _frame.Columns.ToHashSet(); // read once: each name is a call of the library
        return columns.Select(c => names.Contains($"[{c}]") ? $"{function}({c})" : $"{function}([{c}])").ToArray();
    }
}
