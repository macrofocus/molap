# MOLAP's networks benchmark

The algorithms on networks of MOLAP (`org.molap.network` and `org.molap.graph`), the same Kotlin program
(`NetworksBenchmark.kt`) on every platform: on the JVM and as a native program for macOS, each on all processors and on one, and
on Node.js as WebAssembly (Kotlin/Wasm) and JavaScript (Kotlin/JS), which have one thread, as in a browser. Beside them
[igraph](https://igraph.org), a library written in C, through its Python package (`igraph_benchmark.py`).

```bash
PYTHON=/path/to/python benchmark/networks/run.sh        # a Python with igraph
PLATFORMS="jvm wasm" benchmark/networks/run.sh
```

It needs a JDK, Node.js and, for the native program, a Mac with Apple silicon. The table goes to
`benchmark/results/networks/networks.md`.

- **The networks:** 100,000 nodes with a million links, undirected, where three of five links lead to a node that an earlier one
  leads to: the median node has 19 links, the one with the most 93; and one of 10,000 nodes with 100,000 links, for the shortest paths between all nodes. They
  are drawn from the same random numbers everywhere.
- **The times:** the median of five runs after one to warm up, of three where they are slow. The links of each node are gathered before the clock
  starts, but for the first operation; what an algorithm needs beside them, as the distinct neighbors, is in its time.
- **The results:** `report.py` stops if one differs between the platforms. Groups and betweenness must be the same to the last digit, sums that
  are added up in pieces (PageRank, clustering) to nine digits.

What to know when comparing with igraph:

- Its network is made from a ready list of pairs of numbers, that of MOLAP from two tables, whose keys are checked.
- Its betweenness is of the nodes only. MOLAP computes that of the links, the closeness and the diameter with it.
- Its cores count parallel links; they are measured on the network without these, made before the clock starts.
- Its Leiden makes two rounds, which is what it does if not told otherwise; `communities()` goes on until nothing improves any more. Until then igraph's takes
  minutes on this network. The groups of the two differ, and their times do not compare the same work.
- It uses one processor for all of these. So do most of MOLAP's: betweenness is the one that gains much from several.
