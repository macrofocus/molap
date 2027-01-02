// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0
namespace Molap;

/// <summary>
/// Frames registered under names, queried together in SQL: SELECT with joins, WHERE, GROUP BY, HAVING, ORDER BY,
/// LIMIT/OFFSET, UNION/EXCEPT/INTERSECT, subqueries in FROM and WITH. The context keeps the frames registered (a frame
/// may be disposed once registered); dispose the context to release them, or the finalizer does. Several threads may
/// execute queries at once, but not while another registers or unregisters a frame.
/// <code>
/// using var sql = new SqlContext().Register("sales", sales).Register("cantons", cantons);
/// using var revenue = sql.Execute("SELECT c.canton, SUM(s.units * s.price) AS revenue FROM sales s JOIN cantons c ON s.city = c.city GROUP BY c.canton");
/// </code>
/// </summary>
public sealed class SqlContext : IDisposable
{
    private readonly ContextHandle _handle;

    /// <summary>An empty context.</summary>
    public SqlContext()
    {
        _handle = Native.molap_context_new();
        if (_handle.IsInvalid)
        {
            var message = Native.LastError();
            _handle.Dispose();
            throw new MolapException(message);
        }
    }

    /// <summary>The frame registered as the table name (replacing a frame of that name); this context, to chain calls.</summary>
    public SqlContext Register(string name, DataFrame frame)
    {
        ArgumentNullException.ThrowIfNull(name);
        ArgumentNullException.ThrowIfNull(frame);
        if (name.Contains('\n')) throw new ArgumentException("The name of a table has no line break", nameof(name));
        Native.Check(Native.molap_context_register(_handle, name, frame.Handle));
        return this;
    }

    /// <summary>Removes the table name: true if there was one.</summary>
    public bool Unregister(string name)
    {
        var status = Native.molap_context_unregister(_handle, name);
        if (status < 0) throw new MolapException(Native.LastError());
        return status == 1;
    }

    /// <summary>The names of the tables registered, in the order of registration.</summary>
    public string[] Tables
    {
        get
        {
            var text = Native.TakeString(Native.molap_context_tables(_handle));
            return text.Length == 0 ? [] : text.Split('\n');
        }
    }

    /// <summary>The result of the query; a <see cref="MolapException"/> says why and where a query is invalid.</summary>
    public DataFrame Execute(string query) => DataFrame.Holding(Native.molap_context_execute(_handle, query));

    /// <summary>Releases the context and its references to the frames registered.</summary>
    public void Dispose() => _handle.Dispose();
}
