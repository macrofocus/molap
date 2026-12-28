# Coding assistants with MOLAP

Do coding assistants write working code with MOLAP when all they have is `llms-full.txt`, the documentation written for
them (`src/docs/llms`)? This test asks, compiles, runs and compares.

- 30 tasks (`tasks.py`), 26 in Kotlin and 4 in Java: grouping, joins, windows, missing values, SQL, Parquet, the OLAP
  cube, crossfilter, spatial joins. The answers are computed in Python, without MOLAP.
- The assistant gets the documentation and the tasks, and nothing else: no tools, no files, one attempt.
- Its code is compiled and run in an empty Gradle project, against the published artifacts.

It needs Python 3, a JDK and the `claude` command, signed in; a run makes 18 calls (between 1 and 2 USD in December 2026) and
takes a minute or two.

```sh
./gradlew :www-server:llmsContent                       # the documentation, its samples included
python3 benchmark/assistants/run.py               # Sonnet and Haiku; --models for others
python3 benchmark/assistants/run.py --no-doc      # a control: without the documentation
python3 benchmark/assistants/run.py --again       # judge the last answers again, without asking
```

`--doc` takes another file, such as a downloaded https://www.molap.org/llms-full.txt. The answers, and what the assistants
said was missing in the documentation (their `NOTE` lines, the most useful part), are in `build/`. The answers to four
questions on installation are in `build/<model>/questions.md`, to be read by a person.

Run it after changing the documentation or the API, and before a release.

## Results

MOLAP 2026.0.23, 27 December 2026, Sonnet 5.6 and Haiku 5.5, one run each: a difference of a task or two means nothing.
The first 20 tasks showed what the documentation lacked; the 10 later ones were written after its main corrections, so they
are the fairer measure. The last line has four smaller corrections made after seeing the later tasks too.

| Documentation | Sonnet, 20 tasks | Sonnet, 10 later | Haiku, 20 tasks | Haiku, 10 later |
|---|---|---|---|---|
| None | 0 | – | – | – |
| First version | 17 | 7 | 14 | 5 |
| Corrected | 20 | 10 | 19 | 9 |
| Corrected again | 20 | 10 | 20 | 9 |

What was missing: the package of `BasicAutoConverter`, without which no Java compiled; how to read the `path` of a group of
the cube; filling the missing values within groups; which operations keep the order of the rows, and which number them again.
