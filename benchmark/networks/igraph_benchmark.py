# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The operations of NetworksBenchmark.kt that igraph has, on the same networks, printed in the same form (README.md)."""
import time
import igraph


def links(nodes, count):
    state = 108

    def draw(until):
        nonlocal state
        state = (state * 1103515245 + 12345) & 0x7FFFFFFF
        return (state * until) >> 31

    start, end, lengths = [], [], []
    for i in range(count):
        start.append(draw(nodes))
        end.append(draw(nodes) if i < nodes or draw(3) == 0 else end[draw(i)])
        lengths.append(1.0 + draw(100))
    return list(zip(start, end)), lengths


def measure(name, work):
    times, total = [], 0.0
    while len(times) < 4 or len(times) == 5 or (len(times) == 4 and total < 30):
        mark = time.perf_counter()
        work()
        times.append(time.perf_counter() - mark)
        total += times[-1]
    rest = sorted(times[1:])
    print(f"{name}\t{rest[len(rest) // 2] * 1000:.3f}\t", flush=True)


igraph.set_random_number_generator(__import__("random").Random(1))
pairs, _ = links(100_000, 1_000_000)
few, lengths = links(10_000, 100_000)
_, long = links(100_000, 1_000_000)
large = igraph.Graph(100_000, pairs)
small = igraph.Graph(10_000, few)
# igraph counts parallel links in the cores
simple = large.copy().simplify()
measure("Network from two tables", lambda: igraph.Graph(100_000, pairs))
measure("Components", lambda: large.connected_components().membership)
measure("PageRank", lambda: large.pagerank())
measure("Triangles and clustering", lambda: large.transitivity_local_undirected(mode="zero"))
measure("Cores", lambda: simple.coreness())
measure("Communities (Leiden)", lambda: large.community_leiden(objective_function="modularity"))
measure("Communities (Louvain)", lambda: large.community_multilevel())
measure("Distances from a node, by length", lambda: large.distances(0, weights=long))
measure("Betweenness, 100 of the nodes", lambda: large.betweenness(sources=range(0, 100_000, 1000)))
measure("Betweenness, 10,000 nodes", lambda: small.betweenness())
measure("Betweenness by length, 10,000 nodes", lambda: small.betweenness(weights=lengths))
