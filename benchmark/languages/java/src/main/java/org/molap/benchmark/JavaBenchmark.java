/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark;

import kotlin.Pair;
import kotlin.Unit;
import kotlin.jvm.JvmClassMappingKt;
import kotlinx.io.CoreKt;
import kotlinx.io.JvmCoreKt;
import kotlinx.io.Sink;
import org.molap.convert.BasicAutoConverter;
import org.molap.csv.ReadCsvKt;
import org.molap.csv.WriteCsvColumnsKt;
import org.molap.dataframe.ColumnSliceKt;
import org.molap.dataframe.ColumnStoreDataFrame;
import org.molap.dataframe.ColumnStoreDataFrameKt;
import org.molap.dataframe.DataColumnKt;
import org.molap.dataframe.DataFrame;
import org.molap.dataframe.DescribeKt;
import org.molap.dataframe.ExpressionsKt;
import org.molap.dataframe.GroupByKt;
import org.molap.dataframe.OperationsKt;
import tech.tablesaw.api.ColumnType;
import tech.tablesaw.api.StringColumn;
import tech.tablesaw.api.Table;
import tech.tablesaw.io.csv.CsvReadOptions;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static tech.tablesaw.aggregate.AggregateFunctions.count;
import static tech.tablesaw.aggregate.AggregateFunctions.mean;
import static tech.tablesaw.aggregate.AggregateFunctions.sum;

/**
 * MOLAP against Tablesaw from Java, on the common benchmark of every language (benchmark/languages/README.md):
 * the twelve operations on the million rows of dataset.csv, each result materialised (MOLAP's views copied into a
 * column store with toColumnStore) and checked against MOLAP's, the median of 5 timed runs after 5 warm-up runs (the
 * JIT compiles the code of both libraries during the warm-up). MOLAP is called through its Kotlin API, as Java sees it
 * (the facade classes ReadCsvKt, ExpressionsKt, OperationsKt, GroupByKt, DescribeKt…, see examples/java).
 */
public final class JavaBenchmark {
    private static final int WARMUP = 5;
    private static final int RUNS = 5;
    private static final int CATEGORIES = 1000;

    /** What the runs return, so that the JIT cannot drop their work. */
    static volatile Object sink;

    record Result(String name, double molapMs, double otherMs) {}

    private final List<Result> results = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        String dataset = env("DATASET", "build/dataframe-benchmark/dataset.csv");
        String out = env("OUT", "benchmark/results/languages/java-tablesaw.json");
        if (!new File(dataset).exists()) {
            throw new IllegalStateException("No " + dataset + ": run benchmark/run.sh or python3 benchmark/languages/make_dataset.py");
        }
        new JavaBenchmark().run(dataset, out);
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isEmpty() ? fallback : v;
    }

    // ---- MOLAP ------------------------------------------------------------------------------------------------------

    static ColumnStoreDataFrame<Integer, String> molapRead(String path) throws IOException {
        String text = Files.readString(Path.of(path));
        return ReadCsvKt.readCsv(ColumnStoreDataFrame.Companion, text, ',', new BasicAutoConverter());
    }

    static ColumnStoreDataFrame<Integer, String> molapCategories() {
        List<Object> names = new ArrayList<>(CATEGORIES);
        List<Object> regions = new ArrayList<>(CATEGORIES);
        double[] weights = new double[CATEGORIES];
        for (int i = 0; i < CATEGORIES; i++) {
            names.add("cat-" + i);
            regions.add("region-" + (i % 10));
            weights[i] = i / 1000.0;
        }
        var string = JvmClassMappingKt.getKotlinClass(String.class);
        return ColumnStoreDataFrameKt.columnStoreOf(
                new Pair<>("category", DataColumnKt.dataColumnOf(string, names)),
                new Pair<>("region", DataColumnKt.dataColumnOf(string, regions)),
                new Pair<>("weight", new org.molap.dataframe.DoubleColumn(weights, null)));
    }

    static <C> ColumnStoreDataFrame<Integer, C> collect(DataFrame<?, C, ?> view) {
        return ColumnStoreDataFrameKt.toColumnStore(view);
    }

    // ---- Tablesaw ---------------------------------------------------------------------------------------------------

    static Table tablesawRead(String path) throws IOException {
        return Table.read().csv(CsvReadOptions.builder(new File(path)).build());
    }

    static Table tablesawCategories() {
        StringColumn names = StringColumn.create("category");
        StringColumn regions = StringColumn.create("region");
        tech.tablesaw.api.DoubleColumn weights = tech.tablesaw.api.DoubleColumn.create("weight");
        for (int i = 0; i < CATEGORIES; i++) {
            names.append("cat-" + i);
            regions.append("region-" + (i % 10));
            weights.append(i / 1000.0);
        }
        return Table.create("categories", names, regions, weights);
    }

    // ---- the run ----------------------------------------------------------------------------------------------------

    void run(String dataset, String out) throws Exception {
        System.out.printf("Rows: %s, JVM %s, %d processors, max heap %d MB%n", dataset, System.getProperty("java.version"),
                Runtime.getRuntime().availableProcessors(), Runtime.getRuntime().maxMemory() >> 20);
        File molapCsv = File.createTempFile("molap-java", ".csv");
        File tablesawCsv = File.createTempFile("tablesaw-java", ".csv");
        molapCsv.deleteOnExit();
        tablesawCsv.deleteOnExit();

        // Read CSV
        compare("Read CSV", () -> unchecked(() -> molapRead(dataset)), () -> unchecked(() -> tablesawRead(dataset)));
        var m = molapRead(dataset);
        Table t = tablesawRead(dataset);
        int rows = m.getRowCount();
        check("Read CSV", rows, t.rowCount());
        check("Read CSV: types", List.of(ColumnType.INTEGER, ColumnType.STRING, ColumnType.DOUBLE, ColumnType.INTEGER), Arrays.asList(t.typeArray()));
        check("Read CSV: types of MOLAP", List.of("Int", "String", "Double", "Int"),
                List.of(simple(m, "id"), simple(m, "category"), simple(m, "value"), simple(m, "qty")));
        var mc = molapCategories();
        Table tc = tablesawCategories();

        // Filter
        compare("Filter",
                () -> collect(ExpressionsKt.filter(m, "value > 0.5")),
                () -> t.where(t.doubleColumn("value").isGreaterThan(0.5)));
        check("Filter", collect(ExpressionsKt.filter(m, "value > 0.5")).getRowCount(), t.where(t.doubleColumn("value").isGreaterThan(0.5)).rowCount());

        // Computed column: the new column computed, the others shared, in a new frame
        Supplier<Table> tablesawAmount = () -> {
            var amount = t.doubleColumn("value").multiply(t.intColumn("qty")).setName("amount");
            return Table.create(t.name(), t.columnArray()).addColumns(amount);
        };
        compare("Computed column", () -> collect(ExpressionsKt.add(m, "amount", "value * qty")), tablesawAmount);
        checkClose("Computed column", sumOf(collect(ExpressionsKt.add(m, "amount", "value * qty")), "amount"),
                tablesawAmount.get().doubleColumn("amount").sum());

        // Sort by value
        compare("Sort by value", () -> collect(OperationsKt.sortBy(m, "value")), () -> t.sortAscendingOn("value"));
        check("Sort by value", Arrays.hashCode(doubles(collect(OperationsKt.sortBy(m, "value")), "value")),
                Arrays.hashCode(t.sortAscendingOn("value").doubleColumn("value").asDoubleArray()));

        // Sort by category, stable: Tablesaw's sort is a quicksort (not stable), so ties are ordered by id, the order of the file
        compare("Sort by category", () -> collect(OperationsKt.sortBy(m, "category")), () -> t.sortAscendingOn("category", "id"));
        check("Sort by category", Arrays.hashCode(ints(collect(OperationsKt.sortBy(m, "category")), "id")),
                Arrays.hashCode(t.sortAscendingOn("category", "id").intColumn("id").asIntArray()));

        // Group by, sum
        compare("Group by, sum",
                () -> collect(GroupByKt.groupBy(m, "category").sum("value")),
                () -> t.summarize("value", sum).by("category"));
        checkGroups("Group by, sum", collect(GroupByKt.groupBy(m, "category").sum("value")), "value",
                t.summarize("value", sum).by("category"), "Sum [value]");

        // Group by, 3 aggregates: Tablesaw applies each function to each column given, so sum(value) by one summarize
        // and mean(qty), count by another, side by side (the same groups in the same order)
        Supplier<DataFrame<Integer, String, Object>> molap3 = () -> collect(GroupByKt.groupBy(m, "category").aggregate(a -> {
            a.sum("value", "sum");
            a.mean("qty", "mean");
            a.count("count");
            return Unit.INSTANCE;
        }));
        Supplier<Table> tablesaw3 = () -> {
            Table sums = t.summarize("value", sum).by("category");
            Table others = t.summarize("qty", mean, count).by("category");
            return sums.addColumns(others.column(1), others.column(2));
        };
        compare("Group by, 3 aggregates", molap3::get, tablesaw3);
        {
            var g = molap3.get();
            Table tg = tablesaw3.get();
            checkGroups("Group by, 3 aggregates: sum", g, "sum", tg, "Sum [value]");
            checkGroups("Group by, 3 aggregates: mean", g, "mean", tg, "Mean [qty]");
            checkGroups("Group by, 3 aggregates: count", g, "count", tg, "Count [qty]");
        }

        // Join
        compare("Join",
                () -> collect(OperationsKt.innerJoin(m, mc, new String[]{"category"}, new Pair<>("", "_right"))),
                () -> t.joinOn("category").inner(tc));
        {
            var j = collect(OperationsKt.innerJoin(m, mc, new String[]{"category"}, new Pair<>("", "_right")));
            Table tj = t.joinOn("category").inner(tc);
            check("Join", j.getRowCount(), tj.rowCount());
            checkClose("Join: weight", sumOf(j, "weight"), tj.doubleColumn("weight").sum());
        }

        // Filter, group by
        compare("Filter, group by",
                () -> collect(GroupByKt.groupBy(ExpressionsKt.filter(m, "value > 0.5"), "category").sum("qty")),
                () -> t.where(t.doubleColumn("value").isGreaterThan(0.5)).summarize("qty", sum).by("category"));
        checkGroups("Filter, group by", collect(GroupByKt.groupBy(ExpressionsKt.filter(m, "value > 0.5"), "category").sum("qty")), "qty",
                t.where(t.doubleColumn("value").isGreaterThan(0.5)).summarize("qty", sum).by("category"), "Sum [qty]");

        // Unique
        compare("Unique",
                () -> collect(OperationsKt.select(OperationsKt.distinct(m, "category"), "category")),
                () -> t.stringColumn("category").unique());
        {
            Set<Object> molap = new HashSet<>(Arrays.asList(ColumnSliceKt.readValues(
                    collect(OperationsKt.select(OperationsKt.distinct(m, "category"), "category")), "category")));
            Set<Object> tablesaw = new HashSet<>(t.stringColumn("category").unique().asList());
            check("Unique: count", CATEGORIES, molap.size());
            check("Unique", molap, tablesaw);
        }

        // Value counts
        compare("Value counts",
                () -> DescribeKt.valueCounts(m, "category", true),
                () -> t.stringColumn("category").countByCategory());
        {
            var vc = DescribeKt.valueCounts(m, "category", true);
            Map<Object, Long> molap = new HashMap<>();
            Object[] keys = ColumnSliceKt.readValues(vc, "category");
            Object[] counts = ColumnSliceKt.readValues(vc, "count");
            for (int i = 0; i < keys.length; i++) molap.put(keys[i], ((Number) counts[i]).longValue());
            Table tv = t.stringColumn("category").countByCategory();
            Map<Object, Long> tablesaw = new HashMap<>();
            for (int i = 0; i < tv.rowCount(); i++) tablesaw.put(tv.stringColumn(0).get(i), ((Number) tv.column(1).get(i)).longValue());
            check("Value counts", molap, tablesaw);
        }

        // Write CSV
        compare("Write CSV",
                () -> unchecked(() -> {
                    try (Sink s = CoreKt.buffered(JvmCoreKt.asSink(new FileOutputStream(molapCsv)))) {
                        WriteCsvColumnsKt.writeCsv(m, s, ',');
                    }
                    return molapCsv.length();
                }),
                () -> unchecked(() -> {
                    t.write().csv(tablesawCsv);
                    return tablesawCsv.length();
                }));
        check("Write CSV: lines of MOLAP", rows + 1L, lines(molapCsv));
        check("Write CSV: lines of Tablesaw", rows + 1L, lines(tablesawCsv));
        check("Write CSV: rows read back", rows, molapRead(molapCsv.getPath()).getRowCount());

        write(out, rows);
    }

    // ---- timing -----------------------------------------------------------------------------------------------------

    interface Run {
        Object get() throws Exception;
    }

    private static Object unchecked(Run run) {
        try {
            return run.get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static double median(Supplier<?> run) {
        for (int i = 0; i < WARMUP; i++) sink = run.get();
        double[] times = new double[RUNS];
        for (int i = 0; i < RUNS; i++) {
            long start = System.nanoTime();
            sink = run.get();
            times[i] = (System.nanoTime() - start) / 1e6;
        }
        Arrays.sort(times);
        return times[RUNS / 2];
    }

    private void compare(String name, Supplier<?> molap, Supplier<?> other) {
        System.gc();
        double m = median(molap);
        System.gc();
        double o = median(other);
        results.add(new Result(name, m, o));
        System.out.printf(Locale.ROOT, "%-24s MOLAP %9.2f ms   Tablesaw %9.2f ms   %6.2fx%n", name, m, o, o / m);
    }

    // ---- checks -----------------------------------------------------------------------------------------------------

    private static void check(String what, Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError(what + ": MOLAP " + expected + ", Tablesaw " + actual);
    }

    private static void checkClose(String what, double expected, double actual) {
        if (Math.abs(expected - actual) > 1e-9 * Math.max(1, Math.abs(expected))) {
            throw new AssertionError(what + ": MOLAP " + expected + ", Tablesaw " + actual);
        }
    }

    private static String simple(DataFrame<?, String, ?> df, String column) {
        return df.getColumnClass(column).getSimpleName();
    }

    private static double sumOf(DataFrame<?, String, ?> df, String column) {
        double s = 0;
        for (double v : doubles(df, column)) s += v;
        return s;
    }

    private static double[] doubles(DataFrame<?, String, ?> df, String column) {
        Object[] values = ColumnSliceKt.readValues(df, column);
        double[] out = new double[values.length];
        for (int i = 0; i < values.length; i++) out[i] = ((Number) values[i]).doubleValue();
        return out;
    }

    private static int[] ints(DataFrame<?, String, ?> df, String column) {
        Object[] values = ColumnSliceKt.readValues(df, column);
        int[] out = new int[values.length];
        for (int i = 0; i < values.length; i++) out[i] = ((Number) values[i]).intValue();
        return out;
    }

    /** The groups of MOLAP's [column] and Tablesaw's [otherColumn], by category, equal (to 1e-9). */
    private static void checkGroups(String what, DataFrame<?, String, ?> molap, String column, Table tablesaw, String otherColumn) {
        check(what + ": groups", CATEGORIES, molap.getRowCount());
        check(what + ": groups of Tablesaw", CATEGORIES, tablesaw.rowCount());
        Map<Object, Double> m = new HashMap<>();
        Object[] keys = ColumnSliceKt.readValues(molap, "category");
        double[] values = doubles(molap, column);
        for (int i = 0; i < keys.length; i++) m.put(keys[i], values[i]);
        for (int i = 0; i < tablesaw.rowCount(); i++) {
            Object key = tablesaw.stringColumn("category").get(i);
            double other = ((Number) tablesaw.column(otherColumn).get(i)).doubleValue();
            checkClose(what + " of " + key, m.get(key), other);
        }
    }

    private static long lines(File file) throws IOException {
        try (BufferedReader r = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            return r.lines().count();
        }
    }

    // ---- output -----------------------------------------------------------------------------------------------------

    private void write(String out, int rows) throws IOException {
        String jvm = System.getProperty("java.vm.vendor") + " " + System.getProperty("java.runtime.version");
        String tablesawVersion = Table.class.getPackage().getImplementationVersion();
        if (tablesawVersion == null) tablesawVersion = "0.44.4";
        String molapVersion = System.getProperty("molap.version", "?");
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        json.append("  \"language\": \"Java\",\n");
        json.append("  \"library\": \"Tablesaw\",\n");
        json.append("  \"machine\": ").append(quote(System.getenv().getOrDefault("MOLAP_BENCHMARK_MACHINE", "Apple M1 Ultra, 20 cores, macOS " + System.getProperty("os.version").split("\\.")[0]) + ", " + jvm + ", -Xmx8g")).append(",\n");
        json.append("  \"date\": \"").append(LocalDate.now()).append("\",\n");
        json.append("  \"rows\": ").append(rows).append(",\n");
        json.append("  \"title\": \"Java: MOLAP vs Tablesaw\",\n");
        json.append("  \"source\": \"benchmark/languages/java (./gradlew :molap-benchmark-java:run)\",\n");
        json.append("  \"notes\": ").append(quote("MOLAP " + molapVersion + " through its Kotlin API called from Java (ReadCsvKt.readCsv into a "
                + "ColumnStoreDataFrame, ExpressionsKt.filter and add with expressions, OperationsKt.sortBy, innerJoin, distinct, "
                + "GroupByKt.groupBy, DescribeKt.valueCounts, WriteCsvColumnsKt.writeCsv), every view copied into a column store "
                + "(toColumnStore) inside the timing; Tablesaw " + tablesawVersion + " (tablesaw-core) on its defaults. Both on "
                + "their defaults for threads: MOLAP parses the columns of a CSV in parallel and runs its group-bys, join, distinct "
                + "values and value counts (from 131,072 rows) and the copying of its views on several threads, Tablesaw sorts "
                + "with a parallel quicksort, the rest runs on one thread in both. Tablesaw's sort is not stable: Sort by category sorts by "
                + "category then id (the order of the file) to give the same rows as MOLAP's stable sort. Group by, 3 aggregates "
                + "in Tablesaw is two summarize calls (sum of value; mean of qty and count) put side by side, since one "
                + "summarize applies every function to every column. Tablesaw keeps the number of rows of each value in the "
                + "dictionary of a string column as it builds it, so Unique and Value counts read the dictionary (1,000 entries) "
                + "where MOLAP goes through the codes of the million rows. Read CSV includes reading the file in both. "
                + "JVM: 5 warm-up runs (for the JIT) then 5 timed runs per operation, the median; every result checked equal "
                + "(row counts, sums per group, the order of the sorted rows, the distinct values and counts).")).append(",\n");
        json.append("  \"operations\": [\n");
        for (int i = 0; i < results.size(); i++) {
            Result r = results.get(i);
            json.append(String.format(Locale.ROOT, "    { \"name\": %s, \"molap_ms\": %s, \"other_ms\": %s }%s%n",
                    quote(r.name()), round(r.molapMs()), round(r.otherMs()), i < results.size() - 1 ? "," : ""));
        }
        json.append("  ]\n}\n");
        Files.writeString(Path.of(out), json.toString());
        System.out.println("Written " + out);
    }

    private static String round(double ms) {
        return ms >= 100 ? String.format(Locale.ROOT, "%.1f", ms) : ms >= 1 ? String.format(Locale.ROOT, "%.2f", ms) : String.format(Locale.ROOT, "%.3f", ms);
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
