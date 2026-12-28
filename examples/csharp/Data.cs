// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

/// <summary>The data of the examples: sales.csv (12 rows) next to the tests, the working directory set to theirs.</summary>
public static class Data
{
    static Data() => Directory.SetCurrentDirectory(AppContext.BaseDirectory);

    /// <summary>The sales, read as "Creating frames" reads them.</summary>
    public static DataFrame Sales() => DataFrame.ReadCsv(Path.Combine(AppContext.BaseDirectory, "sales.csv"));

    /// <summary>Makes sure the working directory is that of sales.csv.</summary>
    public static void Init() { }
}

/// <summary>A test class with the sales, released after each test.</summary>
public abstract class WithSales : IDisposable
{
    protected readonly DataFrame sales;

    protected WithSales()
    {
        Data.Init();
        sales = Data.Sales();
    }

    public virtual void Dispose() => sales.Dispose();
}
