// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0
namespace Molap;

/// <summary>
/// Builds a frame column by column from arrays (copied into MOLAP when built):
/// <code>new DataFrameBuilder().Add("city", new[] { "Zurich", "Geneva" }).Add("units", new[] { 3, 10 }).Build()</code>
/// </summary>
public sealed class DataFrameBuilder
{
    private readonly List<(string Name, Array Values)> _columns = [];

    // compared exactly: to "is", a uint[] is an int[] too, and its large values would become negative
    private static readonly HashSet<Type> Types =
    [
        typeof(double[]), typeof(double?[]), typeof(int[]), typeof(int?[]), typeof(long[]), typeof(long?[]), typeof(bool[]), typeof(bool?[]),
        typeof(string[]), typeof(DateOnly[]), typeof(DateOnly?[]), typeof(DateTime[]), typeof(DateTime?[]),
    ];

    /// <summary>A column of double[] values.</summary>
    public DataFrameBuilder Add(string name, double[] values) => Add(name, (Array)values);
    /// <summary>A column of double?[] values.</summary>
    public DataFrameBuilder Add(string name, double?[] values) => Add(name, (Array)values);
    /// <summary>A column of int[] values.</summary>
    public DataFrameBuilder Add(string name, int[] values) => Add(name, (Array)values);
    /// <summary>A column of int?[] values.</summary>
    public DataFrameBuilder Add(string name, int?[] values) => Add(name, (Array)values);
    /// <summary>A column of long[] values.</summary>
    public DataFrameBuilder Add(string name, long[] values) => Add(name, (Array)values);
    /// <summary>A column of long?[] values.</summary>
    public DataFrameBuilder Add(string name, long?[] values) => Add(name, (Array)values);
    /// <summary>A column of bool[] values.</summary>
    public DataFrameBuilder Add(string name, bool[] values) => Add(name, (Array)values);
    /// <summary>A column of bool?[] values.</summary>
    public DataFrameBuilder Add(string name, bool?[] values) => Add(name, (Array)values);
    /// <summary>A column of string?[] values.</summary>
    public DataFrameBuilder Add(string name, string?[] values) => Add(name, (Array)values);
    /// <summary>A column of dates (type <c>date</c>).</summary>
    public DataFrameBuilder Add(string name, DateOnly[] values) => Add(name, (Array)values);
    /// <summary>A column of dates (type <c>date</c>), null where missing.</summary>
    public DataFrameBuilder Add(string name, DateOnly?[] values) => Add(name, (Array)values);
    /// <summary>A column of date-times of no time zone (type <c>datetime</c>): the date and time as written, whatever their Kind.</summary>
    public DataFrameBuilder Add(string name, DateTime[] values) => Add(name, (Array)values);
    /// <summary>A column of date-times of no time zone (type <c>datetime</c>), null where missing.</summary>
    public DataFrameBuilder Add(string name, DateTime?[] values) => Add(name, (Array)values);

    /// <summary>A column of an array of double, int, long, bool, string, DateOnly or DateTime, or their nullable forms.</summary>
    public DataFrameBuilder Add(string name, Array values)
    {
        ArgumentNullException.ThrowIfNull(name);
        ArgumentNullException.ThrowIfNull(values);
        if (!Types.Contains(values.GetType()))
            throw new ArgumentException($"Unsupported column type {values.GetType().Name} for '{name}' (double, int, long, bool, string, DateOnly, DateTime, or their nullable forms)");
        if (_columns.Any(c => c.Name == name))
            throw new ArgumentException($"Column '{name}' is already added", nameof(name));
        if (_columns.Count > 0 && _columns[0].Values.Length != values.Length)
            throw new ArgumentException($"Column '{name}' has {values.Length} values, '{_columns[0].Name}' has {_columns[0].Values.Length}");
        _columns.Add((name, values));
        return this;
    }

    /// <summary>The frame of the columns added.</summary>
    public unsafe DataFrame Build()
    {
        var rows = _columns.Count > 0 ? _columns[0].Values.Length : 0;
        var b = Native.molap_builder_new(rows);
        if (b == IntPtr.Zero) throw new MolapException(Native.LastError());
        try
        {
            foreach (var (name, values) in _columns)
            {
                var status = values switch
                {
                    double[] v => AddF64(b, name, v, null),
                    double?[] v => AddF64(b, name, v.Select(x => x ?? double.NaN).ToArray(), Validity(v.Select(x => x.HasValue))),
                    int[] v => AddI32(b, name, v, null),
                    int?[] v => AddI32(b, name, v.Select(x => x ?? 0).ToArray(), Validity(v.Select(x => x.HasValue))),
                    long[] v => AddI64(b, name, v, null),
                    long?[] v => AddI64(b, name, v.Select(x => x ?? 0).ToArray(), Validity(v.Select(x => x.HasValue))),
                    bool[] v => AddBool(b, name, v.Select(x => x ? (byte)1 : (byte)0).ToArray(), null),
                    bool?[] v => AddBool(b, name, v.Select(x => x == true ? (byte)1 : (byte)0).ToArray(), Validity(v.Select(x => x.HasValue))),
                    string[] v => Native.molap_builder_add_str(b, name, v),
                    DateOnly[] v => AddDate(b, name, v.Select(Dates.ToDays).ToArray(), null),
                    DateOnly?[] v => AddDate(b, name, v.Select(x => x is { } d ? Dates.ToDays(d) : 0).ToArray(), Validity(v.Select(x => x.HasValue))),
                    DateTime[] v => AddDateTime(b, name, v.Select(Dates.ToMicros).ToArray(), null),
                    DateTime?[] v => AddDateTime(b, name, v.Select(x => x is { } d ? Dates.ToMicros(d) : 0).ToArray(), Validity(v.Select(x => x.HasValue))),
                    _ => throw new InvalidOperationException(),
                };
                Native.Check(status);
            }
        }
        catch
        {
            Native.molap_builder_free(b); // a builder that will not be finished
            throw;
        }
        return DataFrame.Holding(Native.molap_builder_finish(b));
    }

    private static byte[] Validity(IEnumerable<bool> valid) => valid.Select(x => x ? (byte)1 : (byte)0).ToArray();

    // arrays of length 0 are given a pointer all the same
    private static unsafe int AddF64(IntPtr b, string name, double[] v, byte[]? m)
    {
        var values = v.Length == 0 ? new double[1] : v;
        fixed (double* pv = values) fixed (byte* pm = m) return Native.molap_builder_add_f64(b, name, pv, m == null ? null : pm);
    }

    private static unsafe int AddI32(IntPtr b, string name, int[] v, byte[]? m)
    {
        var values = v.Length == 0 ? new int[1] : v;
        fixed (int* pv = values) fixed (byte* pm = m) return Native.molap_builder_add_i32(b, name, pv, m == null ? null : pm);
    }

    private static unsafe int AddI64(IntPtr b, string name, long[] v, byte[]? m)
    {
        var values = v.Length == 0 ? new long[1] : v;
        fixed (long* pv = values) fixed (byte* pm = m) return Native.molap_builder_add_i64(b, name, pv, m == null ? null : pm);
    }

    private static unsafe int AddDate(IntPtr b, string name, int[] v, byte[]? m)
    {
        var values = v.Length == 0 ? new int[1] : v;
        fixed (int* pv = values) fixed (byte* pm = m) return Native.molap_builder_add_date(b, name, pv, m == null ? null : pm);
    }

    private static unsafe int AddDateTime(IntPtr b, string name, long[] v, byte[]? m)
    {
        var values = v.Length == 0 ? new long[1] : v;
        fixed (long* pv = values) fixed (byte* pm = m) return Native.molap_builder_add_datetime(b, name, pv, m == null ? null : pm);
    }

    private static unsafe int AddBool(IntPtr b, string name, byte[] v, byte[]? m)
    {
        var values = v.Length == 0 ? new byte[1] : v;
        fixed (byte* pv = values) fixed (byte* pm = m) return Native.molap_builder_add_bool(b, name, pv, m == null ? null : pm);
    }
}

/// <summary>Dates as days since 1970-01-01 and date-times as microseconds since 1970-01-01T00:00, as in molap.h.</summary>
internal static class Dates
{
    private static readonly int EpochDay = new DateOnly(1970, 1, 1).DayNumber;
    private static readonly long EpochTicks = DateTime.UnixEpoch.Ticks;

    internal static int ToDays(DateOnly date) => date.DayNumber - EpochDay;

    internal static DateOnly FromDays(int days) =>
        days >= ToDays(DateOnly.MinValue) && days <= ToDays(DateOnly.MaxValue) ? DateOnly.FromDayNumber(days + EpochDay) : throw Beyond("DateOnly");

    /// <summary>The date and time as written (Kind ignored), to the microsecond (rounded down).</summary>
    internal static long ToMicros(DateTime dateTime) => Math.DivRem(dateTime.Ticks - EpochTicks, TimeSpan.TicksPerMicrosecond) switch
    {
        var (q, r) when r < 0 => q - 1,
        var (q, _) => q,
    };

    internal static DateTime FromMicros(long micros, DateTimeKind kind) =>
        // compared first: the ticks of a year such as 60000 do not fit 64 bits, and would be those of another year
        micros >= ToMicros(DateTime.MinValue) && micros <= ToMicros(DateTime.MaxValue)
            ? new(EpochTicks + micros * TimeSpan.TicksPerMicrosecond, kind)
            : throw Beyond("DateTime");

    private static MolapException Beyond(string type) =>
        new($"The column has a date beyond the years 1 to 9999 of {type}: GetStrings gives it as text");
}
