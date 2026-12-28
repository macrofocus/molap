Times in milliseconds, 2026-12-28

| Operation | JVM | JVM, 1 processor | native | native, 1 processor | Wasm | JavaScript | igraph |
|---|---:|---:|---:|---:|---:|---:|---:|
| Network from two tables | 36 | 47 | 46 | 55 | 109 | 204 | 78 |
| Components | 3.2 | 3.2 | 3.5 | 3.5 | 5.1 | 6.2 | 1.9 |
| PageRank | 16 | 33 | 19 | 39 | 67 | 60 | 153 |
| Triangles and clustering | 31 | 37 | 33 | 38 | 92 | 141 | 33 |
| Cores | 21 | 19 | 26 | 24 | 70 | 35 | 15 |
| Communities (Leiden) | 6,935 | 5,588 | 6,630 | 6,180 | 19,042 | 7,585 | 1,114 |
| Communities (Louvain) | 2,005 | 1,923 | 2,751 | 2,715 | 3,194 | 2,518 | 21,292 |
| Distances from a node, by length | 42 | 41 | 50 | 46 | 65 | 59 | 60 |
| Betweenness, 100 of the nodes | 230 | 1,700 | 409 | 2,151 | 3,875 | 2,538 | 1,315 |
| Betweenness, 10,000 nodes | 973 | 10,983 | 1,243 | 13,007 | 23,384 | 18,369 | 7,586 |
| Betweenness by length, 10,000 nodes | 4,047 | 37,002 | 4,569 | 39,483 | 66,563 | 50,201 | 18,301 |
