/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark

import org.apache.spark.sql.{Row, SparkSession, DataFrame as SparkFrame, functions as F}
import org.apache.spark.sql.types.{DataTypes, StructField, StructType}
import org.molap.api.Frame

import java.nio.file.{Files, Path, Paths}
import java.time.LocalDate
import scala.jdk.CollectionConverters.*

/**
 * MOLAP against Spark in local mode, from Scala 3, on the common benchmark of benchmark/languages (README.md):
 * the twelve operations on the million rows of dataset.csv, each 5 warm-up runs (the JIT's, and Spark's code
 * generation) then 5 timed runs, the median reported. MOLAP through org.molap.api.Frame, its column store, every
 * view collected; Spark on its defaults (local[*]), the data read once and cached as Spark would hold a table in
 * memory, every result materialised: the rows written to Spark's no-op sink (all columns computed, nothing kept) or
 * collected to the driver for the small ones. The size and a checksum of every result are checked to be equal.
 *
 * Arguments: the dataset, the JSON file to write, the version of Spark.
 */
object SparkBenchmark:
  private val Warmup = 5
  private val Runs = 5
  private val Categories = 1000

  /** The size of a result and a checksum of it, to check both libraries did the same work. */
  private final case class Check(rows: Long, checksum: Double)

  private final case class Timing(firstMs: Double, medianMs: Double)

  private def median(xs: Seq[Double]): Double = { val s = xs.sorted; s(s.size / 2) }

  /** [warm-up runs, the first of which is timed too] then [timed runs]: the first and the median time. */
  private def measure[T](block: () => T): (Timing, T) =
    var last: T = null.asInstanceOf[T]
    var first = 0.0
    for i <- 0 until Warmup do
      System.gc()
      val t0 = System.nanoTime()
      last = block()
      if i == 0 then first = (System.nanoTime() - t0) / 1e6
    val times = for _ <- 0 until Runs yield
      System.gc()
      val t0 = System.nanoTime()
      last = block()
      (System.nanoTime() - t0) / 1e6
    (Timing(first, median(times)), last)

  private def same(a: Check, b: Check): Boolean =
    a.rows == b.rows && math.abs(a.checksum - b.checksum) <= 1e-9 * math.max(1.0, math.abs(a.checksum))

  def main(args: Array[String]): Unit =
    val dataset = Paths.get(args(0))
    val output = Paths.get(args(1))
    val sparkVersion = args(2)
    require(Files.exists(dataset), s"$dataset is missing: run benchmark/run.sh or benchmark/languages/make_dataset.py")
    val scratch = Files.createTempDirectory("molap-spark-bench")

    // ---- MOLAP ------------------------------------------------------------------------------------------------------
    val names = (0 until Categories).map(i => s"cat-$i").toArray
    val categoriesFrame = Frame.Companion.of(
      Array("category", "region", "weight"),
      Array[AnyRef](names, (0 until Categories).map(i => s"region-${i % 10}").toArray, Array.tabulate(Categories)(_ / 1000.0)),
    )
    def sumOf(f: Frame, column: String): Double = f.doubles(column).sum
    def headHash(f: Frame, column: String, n: Int): Double = f.strings(column).take(n).map(_.hashCode.toLong).sum.toDouble
    def headSum(f: Frame, column: String, n: Int): Double = f.doubles(column).take(n).sum

    val molapCsv = Files.createTempFile(scratch, "molap", ".csv")
    var data: Frame = null
    val molap = Seq[(String, () => Frame, Frame => Check)](
      ("Read CSV", () => Frame.Companion.readCsv(Files.readString(dataset), ','), f => Check(f.getRowCount, sumOf(f, "value"))),
      ("Filter", () => data.filter("value > 0.5").collect(), f => Check(f.getRowCount, sumOf(f, "value"))),
      ("Computed column", () => data.withColumn("amount", "value * qty").collect(), f => Check(f.getRowCount, sumOf(f, "amount"))),
      ("Sort by value", () => data.sort(Array("value"), null).collect(), f => Check(f.getRowCount, headSum(f, "value", 1000))),
      ("Sort by category", () => data.sort(Array("category"), null).collect(), f => Check(f.getRowCount, headHash(f, "category", 5000))),
      ("Group by, sum", () => data.groupBy("category").agg("sum(value) as value").collect(), f => Check(f.getRowCount, sumOf(f, "value"))),
      ("Group by, 3 aggregates", () => data.groupBy("category").agg("sum(value) as sum", "mean(qty) as mean", "count() as count").collect(),
        f => Check(f.getRowCount, sumOf(f, "sum") + sumOf(f, "mean") + sumOf(f, "count"))),
      ("Join", () => data.join(categoriesFrame, Array("category"), "inner", "_right").collect(), f => Check(f.getRowCount, sumOf(f, "weight"))),
      ("Filter, group by", () => data.filter("value > 0.5").groupBy("category").agg("sum(qty) as qty").collect(), f => Check(f.getRowCount, sumOf(f, "qty"))),
      ("Unique", () => data.select("category").distinct().collect(), f => Check(f.getRowCount, 0)),
      ("Value counts", () => data.valueCounts("category").collect(), f => Check(f.getRowCount, sumOf(f, f.columnNames().last))),
      ("Write CSV", () => { Files.writeString(molapCsv, data.toCsv(',')); data },
        _ => Check(Files.lines(molapCsv).count() - 1, 0)),
    )
    val molapResults = molap.map { case (name, block, check) =>
      val (timing, result) = measure(block)
      if name == "Read CSV" then data = result
      val c = check(result)
      println(f"MOLAP  $name%-24s ${timing.medianMs}%10.2f ms (first ${timing.firstMs}%.1f)  $c")
      name -> (timing, c)
    }.toMap
    val molapRead = data
    data = null

    // ---- Spark ------------------------------------------------------------------------------------------------------
    val t0 = System.nanoTime()
    val spark = SparkSession.builder().master("local[*]").appName("molap-benchmark")
      .config("spark.ui.enabled", "false")
      .config("spark.sql.warehouse.dir", scratch.resolve("warehouse").toString)
      .getOrCreate()
    val startMs = (System.nanoTime() - t0) / 1e6
    spark.sparkContext.setLogLevel("WARN")
    println(f"Spark ${spark.version} started in $startMs%.0f ms, default parallelism ${spark.sparkContext.defaultParallelism}")

    val schema = StructType(Array(
      StructField("category", DataTypes.StringType, false),
      StructField("region", DataTypes.StringType, false),
      StructField("weight", DataTypes.DoubleType, false),
    ))
    val categoriesSpark = spark.createDataFrame(
      (0 until Categories).map(i => Row(s"cat-$i", s"region-${i % 10}", i / 1000.0)).asJava, schema).cache()
    categoriesSpark.count()

    /** All the rows of a result computed (every column) and dropped: Spark's no-op sink, as its own benchmarks do. */
    def noop(df: SparkFrame): SparkFrame = { df.write.format("noop").mode("overwrite").save(); df }
    def sumOfS(df: SparkFrame, column: String): Double = df.agg(F.sum(column)).first().get(0) match
      case n: Number => n.doubleValue()
      case null => 0.0
    def rowsSum(rows: Array[Row], column: Int): Double = rows.map(r => r.get(column).asInstanceOf[Number].doubleValue()).sum

    val sparkCsv = scratch.resolve("spark-csv").toString
    var cached: SparkFrame = null
    val sparkOps = Seq[(String, () => AnyRef, AnyRef => Check)](
      ("Read CSV", () => {
        if cached != null then cached.unpersist(true)
        val df = spark.read.option("header", "true").option("inferSchema", "true").csv(dataset.toString).cache()
        df.count()
        cached = df
        df
      }, r => { val df = r.asInstanceOf[SparkFrame]; Check(df.count(), sumOfS(df, "value")) }),
      ("Filter", () => noop(cached.filter(F.col("value") > 0.5)),
        r => { val df = r.asInstanceOf[SparkFrame]; Check(df.count(), sumOfS(df, "value")) }),
      ("Computed column", () => noop(cached.withColumn("amount", F.col("value") * F.col("qty"))),
        r => { val df = r.asInstanceOf[SparkFrame]; Check(df.count(), sumOfS(df, "amount")) }),
      ("Sort by value", () => noop(cached.orderBy(F.col("value").asc)),
        r => { val df = r.asInstanceOf[SparkFrame]; Check(df.count(), rowsSum(df.limit(1000).select("value").collect(), 0)) }),
      ("Sort by category", () => noop(cached.orderBy(F.col("category").asc)),
        r => { val df = r.asInstanceOf[SparkFrame]
          Check(df.count(), df.limit(5000).select("category").collect().map(_.getString(0).hashCode.toLong).sum.toDouble) }),
      ("Group by, sum", () => cached.groupBy("category").agg(F.sum("value")).collect(),
        r => { val rows = r.asInstanceOf[Array[Row]]; Check(rows.length, rowsSum(rows, 1)) }),
      ("Group by, 3 aggregates", () => cached.groupBy("category").agg(F.sum("value"), F.avg("qty"), F.count(F.lit(1))).collect(),
        r => { val rows = r.asInstanceOf[Array[Row]]; Check(rows.length, rowsSum(rows, 1) + rowsSum(rows, 2) + rowsSum(rows, 3)) }),
      ("Join", () => noop(cached.join(categoriesSpark, "category")),
        r => { val df = r.asInstanceOf[SparkFrame]; Check(df.count(), sumOfS(df, "weight")) }),
      ("Filter, group by", () => cached.filter(F.col("value") > 0.5).groupBy("category").agg(F.sum("qty")).collect(),
        r => { val rows = r.asInstanceOf[Array[Row]]; Check(rows.length, rowsSum(rows, 1)) }),
      ("Unique", () => cached.select("category").distinct().collect(),
        r => Check(r.asInstanceOf[Array[Row]].length, 0)),
      ("Value counts", () => cached.groupBy("category").count().collect(),
        r => { val rows = r.asInstanceOf[Array[Row]]; Check(rows.length, rowsSum(rows, 1)) }),
      ("Write CSV", () => { cached.write.mode("overwrite").option("header", "true").csv(sparkCsv); cached },
        _ => {
          val parts = Files.list(Paths.get(sparkCsv)).iterator().asScala.filter(_.getFileName.toString.endsWith(".csv")).toList
          Check(parts.map(p => Files.lines(p).count() - 1).sum, 0)
        }),
    )
    val sparkResults = sparkOps.map { case (name, block, check) =>
      val (timing, result) = measure(block)
      val c = check(result)
      println(f"Spark  $name%-24s ${timing.medianMs}%10.2f ms (first ${timing.firstMs}%.1f)  $c")
      name -> (timing, c)
    }.toMap
    val partitions = cached.rdd.getNumPartitions
    val shufflePartitions = spark.conf.get("spark.sql.shuffle.partitions")
    val aqe = spark.conf.get("spark.sql.adaptive.enabled")
    // tuned for one machine: as many shuffle partitions as cores (an extra column; the chart uses the defaults)
    val cores = Runtime.getRuntime.availableProcessors()
    spark.conf.set("spark.sql.shuffle.partitions", cores.toString)
    val tunedResults = sparkOps.filter(_._1 != "Read CSV").map { case (name, block, check) =>
      val (timing, result) = measure(block)
      val c = check(result)
      println(f"Spark* $name%-24s ${timing.medianMs}%10.2f ms (first ${timing.firstMs}%.1f)  $c")
      name -> timing
    }.toMap
    spark.stop()

    // ---- checks and the JSON ----------------------------------------------------------------------------------------
    val order = molap.map(_._1)
    val mismatches = order.filterNot(n => same(molapResults(n)._2, sparkResults(n)._2))
    mismatches.foreach(n => println(s"MISMATCH $n: MOLAP ${molapResults(n)._2}, Spark ${sparkResults(n)._2}"))

    def num(v: Double): String = f"$v%.2f"
    val ops = order.map { n =>
      val (m, _) = molapResults(n)
      val (s, _) = sparkResults(n)
      s"""    { "name": "$n", "molap_ms": ${num(m.medianMs)}, "other_ms": ${num(s.medianMs)}, "molap_first_run_ms": ${num(m.firstMs)}, "spark_first_run_ms": ${num(s.firstMs)}""" +
        tunedResults.get(n).map(t => s""", "spark_${cores}_shuffle_partitions_ms": ${num(t.medianMs)}""").getOrElse("") + " }"
    }
    val jvm = s"${System.getProperty("java.vm.name")} ${System.getProperty("java.runtime.version")}"
    val notes =
      s"MOLAP 2026.0.18 (org.molap.api.Frame over its column store, every view collected) and Apache Spark $sparkVersion " +
      s"(Scala 2.13 artifacts called from Scala ${scala.util.Properties.versionNumberString}; local[*], $cores cores, its defaults: " +
      s"spark.sql.shuffle.partitions $shufflePartitions, adaptive query execution $aqe) in one JVM ($jvm, 16 GB heap, G1), MOLAP measured " +
      s"before the SparkSession started. Each operation 5 warm-up runs (JIT and Spark's code generation) then 5 timed runs, " +
      s"the median; the first run of each is in the table. Spark reads the CSV with header and inferSchema (two passes) and caches " +
      s"it ($partitions partitions), as a table held in memory; the other operations start from that cache. Results with a row " +
      s"per input row are materialised by Spark's no-op sink (every column computed, nothing kept), the small ones collected; " +
      s"MOLAP's collect() copies its views (filters, sorts, joins, computed columns, and the aggregations, which are views computed when read) into a column store. Spark's sort is not stable (a total order on category only). " +
      s"Spark writes the CSV in parallel as a directory of part files, MOLAP one file. Sizes and checksums of every result " +
      s"checked equal${if mismatches.isEmpty then "" else " except " + mismatches.mkString(", ")}. " +
      s"Spark is built to spread work over a cluster: in local mode each action still plans, generates code and schedules " +
      s"tasks (a few milliseconds of fixed cost per query, which dominates the small results), and starting the SparkSession " +
      f"took $startMs%.0f ms (not counted). The column spark $cores shuffle partitions is Spark again with spark.sql.shuffle.partitions = $cores, the number of cores, a common tuning for one machine."
    val machine = sys.env.getOrElse("MOLAP_BENCHMARK_MACHINE", s"Apple M1 Ultra, $cores cores, macOS ${System.getProperty("os.version").split('.').head}")
    val json =
      s"""{
         |  "language": "Scala",
         |  "library": "Spark $sparkVersion (local)",
         |  "machine": "$machine, $jvm",
         |  "date": "${LocalDate.now()}",
         |  "rows": ${molapResults("Read CSV")._2.rows},
         |  "title": "Scala: MOLAP vs Spark (local mode)",
         |  "source": "benchmark/languages/scala (./gradlew :molap-benchmark-scala:bench)",
         |  "notes": "${notes.replace("\"", "\\\"")}",
         |  "operations": [
         |${ops.mkString(",\n")}
         |  ]
         |}
         |""".stripMargin
    Files.createDirectories(output.getParent)
    Files.writeString(output, json)
    println(s"Wrote $output")
    // the scratch files
    Files.walk(scratch).sorted(java.util.Comparator.reverseOrder()).forEach(p => Files.deleteIfExists(p))
    if molapRead == null then sys.exit(1)
