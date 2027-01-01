#!/usr/bin/env python3
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Do coding assistants write working code with MOLAP from llms-full.txt alone? See README.md.

    ./gradlew :www-server:llmsContent && python3 benchmark/assistants/run.py
"""
import argparse
import json
import os
import re
import shutil
import subprocess
from concurrent.futures import ThreadPoolExecutor

from tasks import C, E, SALES_CSV, T, U

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "../../.."))
BUILD = os.path.join(HERE, "build")
TASKS = T + U

# What the solutions are called with
METER="sensor,hour,kwh\nb,1,\na,1,1.5\na,2,\nb,2,4.0\na,3,2.5\nb,3,\nb,4,\n"
CANT="city,canton\nZurich,ZH\nGeneva,GE\nBern,BE\nLausanne,VD\nBasel,BS\nLucerne,LU\n"
TG="city,units\nZurich,20\nGeneva,15\nChur,3\n"
PTS="name,longitude,latitude\nZurich,8.5417,47.3769\nGeneva,6.1432,46.2044\nBasel,7.5886,47.5596\nBern,7.4474,46.9480\n"
ZONE="POLYGON ((7 47.2, 9.5 47.2, 9.5 47.9, 7 47.9, 7 47.2))"
q = lambda s: json.dumps(s).replace("$","\\$")
args={"t06":"sales, "+q(TG),"t09":q(METER),"t13":"sales, "+q(CANT),"t14":'sales, java.io.File.createTempFile("west", ".parquet")',"u01":"sales, "+q("city,canton\nZurich,ZH\nGeneva,GE\nBasel,BS\n"),"u04":q(PTS)+', mapOf("west" to "POLYGON ((5.9 46, 7 46, 7 47, 5.9 47, 5.9 46))", "empty" to "POLYGON ((0 0, 1 0, 1 1, 0 1, 0 0))", "north" to '+q(ZONE)+")","u05":q(METER),"u07":q("city,2024,2025,2026\nZurich,10,12,9\nBern,4,,6\n"),"t20":q(PTS)+", "+q(ZONE)}

def runner(ids):
    lines="\n".join(f'    run("{i}") {{ {i}.{"Solution." if lang=="Java" else ""}solve({args.get(i,"sales")}) }}' for i,lang,*_ in TASKS if i in ids)
    return f'''package harness
import org.molap.dataframe.DataFrame
fun cell(v: Any?): String = when (v) {{ null -> "null"; is Number -> v.toDouble().toString(); else -> "\\"" + v + "\\"" }}
@Suppress("UNCHECKED_CAST")
fun table(o: Any?): String = when (o) {{
    is DataFrame<*, *, *> -> {{ val d = o as DataFrame<Any?, Any?, Any?>; val c = d.columns().toList()
        "{{\\"columns\\":[" + c.joinToString(",") {{ "\\"" + it + "\\"" }} + "],\\"rows\\":[" + d.rows().joinToString(",") {{ r -> c.joinToString(",", "[", "]") {{ cell(d.getValueAt(r, it)) }} }} + "]}}" }}
    is Pair<*, *> -> "{{\\"rows\\":[[" + cell(o.first) + "," + cell(o.second) + "]]}}"
    is Map<*, *> -> "{{\\"rows\\":[" + o.entries.sortedBy {{ it.key.toString() }}.joinToString(",") {{ "[" + cell(it.key) + "," + cell(it.value) + "]" }} + "]}}"
    is List<*> -> "{{\\"rows\\":[" + o.joinToString(",") {{ "[" + cell(it) + "]" }} + "]}}"
    else -> "{{\\"rows\\":[[" + cell(o) + "]]}}"
}}
fun run(id: String, f: () -> Any?) {{
    val s = try {{ table(f()) }} catch (t: Throwable) {{ "{{\\"error\\":\\"" + t.toString().replace("\\\\", "/").replace("\\"", "'").replace("\\n", " ") + "\\"}}" }}
    println("@@$id " + s.replace("NaN", "\\"NaN\\""))
}}
fun main() {{
    val sales = java.io.File(System.getProperty("sales")).readText()
{lines}
}}
'''
RULES="""Write the solution of each task below with MOLAP (org.molap:molap and org.molap:molap-csv, version {version}), a data frame library for Kotlin and Java. Use MOLAP for the work, not plain collections. You cannot run the code: it will be compiled and run once, as you write it, on the JVM.
Each solution is a complete file. In Kotlin: `package <task id>`, the imports, and the function with the signature given, at the top level. In Java: `package <task id>;`, the imports, and `public class Solution` with the method given.
Answer with one code block per task, each preceded by a line `### <task id>`, and nothing else, but one line `NOTE <task id>: ...` after a block when the documentation left you unsure of something: say what was missing.
"""

Q="""Answer in at most three sentences each, for a developer who asks:
1. I have a Python project. What do I add to requirements.txt to use MOLAP?
2. I have a Node.js project in TypeScript. What is the install command for MOLAP?
3. What do I add to build.gradle.kts to use MOLAP in a Kotlin Multiplatform app for iOS and the browser?
4. Is MOLAP open source, and which Maven repository has it?"""

BUILD_SCRIPT = """plugins { kotlin("jvm") version "KOTLIN"; application }
repositories { mavenCentral(); maven("https://maven.macrofocus.com/releases") }
dependencies { implementation("org.molap:molap:MOLAP"); implementation("org.molap:molap-csv:MOLAP") }
sourceSets { main { kotlin.setSrcDirs(listOf("src")); java.setSrcDirs(listOf("src")) } }
application { mainClass.set("harness.RunnerKt"); applicationDefaultJvmArgs = listOf("-Dsales=SALES") }
"""


def ask(model, name, text, doc):
    """One call of the assistant, without tools, in an empty folder: it sees the documentation and the tasks only."""
    empty = os.path.join(BUILD, "empty")
    os.makedirs(empty, exist_ok=True)
    message = (f"<documentation>\n{doc}\n</documentation>\n\n" if doc else "") + text
    p = subprocess.run(["claude", "-p", "--model", model, "--tools", "", "--system-prompt", "You are a coding assistant.", "--setting-sources", "",
                        "--strict-mcp-config", "--disable-slash-commands", "--no-session-persistence", "--max-budget-usd", "1", "--output-format", "json"],
                       input=message, capture_output=True, text=True, cwd=empty, timeout=300)
    try:
        r = json.loads(p.stdout)
    except ValueError:
        r = {"is_error": True, "result": (p.stderr + p.stdout)[:300]}
    if r.get("is_error"):
        raise SystemExit(f"{model} {name}: {r.get('result')}")
    with open(os.path.join(BUILD, model, name + ".md"), "w", encoding="utf-8") as f:
        f.write(r["result"])
    return model, name, r["result"], r.get("total_cost_usd", 0)


def saved(model, name, text):
    """The answer of the last run to the same call."""
    return model, name, open(os.path.join(BUILD, model, name + ".md"), encoding="utf-8").read(), 0


def same(a, b):
    if isinstance(a, (int, float)) and isinstance(b, (int, float)):
        return abs(a - b) < 1e-6
    if isinstance(a, list):
        return isinstance(b, list) and len(a) == len(b) and all(map(same, a, b))
    return a == b


def judge(model, answers, version, kotlin):
    """Compiles the answers against the published artifacts (leaving out those that do not), runs them, compares."""
    project = os.path.join(BUILD, model, "project")
    src = os.path.join(project, "src")
    shutil.rmtree(src, ignore_errors=True)
    os.makedirs(src)
    write = lambda path, text: open(os.path.join(project, path), "w", encoding="utf-8").write(text)
    write("sales.csv", SALES_CSV)
    write("settings.gradle.kts", 'rootProject.name = "outside"\n')
    write("build.gradle.kts", BUILD_SCRIPT.replace("KOTLIN", kotlin).replace("MOLAP", version).replace("SALES", os.path.join(project, "sales.csv")))
    results, ids = {}, set()
    for i, lang, *_ in TASKS:
        if i in answers:
            os.makedirs(os.path.join(src, i))
            write(f"src/{i}/Solution." + ("java" if lang == "Java" else "kt"), answers[i])
            ids.add(i)
        else:
            results[i] = ("no answer", "")
    out = ""
    while ids:
        write("src/Runner.kt", runner(ids))
        p = subprocess.run([os.path.join(ROOT, "gradlew"), "-p", project, "-q", "run", "--console=plain"], cwd=ROOT, capture_output=True, text=True, timeout=300)
        out, bad = p.stdout + p.stderr, {}
        for line in out.splitlines():
            m = re.search(r"/src/([tu]\d\d)/Solution\.\w+:(.*)", line)
            if m and m[1] in ids and (line.startswith("e:") or ": error:" in line):
                bad.setdefault(m[1], []).append(m[2].strip())
        if not bad:
            break
        for i, errors in bad.items():
            results[i] = ("does not compile", " | ".join(errors[:3]))
            ids.discard(i)
            shutil.rmtree(os.path.join(src, i))
    got = {m[1]: json.loads(m[2]) for m in re.finditer(r"^@@([tu]\d\d) (.*)$", out, re.M)}
    if ids and not got:
        raise SystemExit(f"{model}: nothing ran\n{out[-3000:]}")
    for i in ids:
        g = got.get(i, {"error": "no output"})
        if i == "u09" and "rows" in g:
            g["rows"] = [r for r in g["rows"] if r[1]]  # the regions without an order may be there or not
        if "error" in g:
            results[i] = ("throws", g["error"][:300])
        elif not same(E[i], g["rows"]):
            results[i] = ("wrong", f"{g.get('columns')} {g['rows']}"[:400])
        elif i in C and g["columns"] != C[i].split(","):
            results[i] = ("wrong columns", str(g["columns"]))
        else:
            results[i] = ("ok", "")
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--models", nargs="+", default=["sonnet", "haiku"], help="models of the claude command (default: sonnet haiku)")
    parser.add_argument("--doc", default=os.path.join(ROOT, "www/www-server/build/llms-content/molap/llms/llms-full.txt"), help="the documentation, its samples included")
    parser.add_argument("--no-doc", action="store_true", help="without the documentation, as a control")
    parser.add_argument("--again", action="store_true", help="judge the answers of the last run again, without asking")
    parser.add_argument("--version", help="the version of MOLAP (default: the one the documentation names)")
    args = parser.parse_args()
    if not os.path.isfile(args.doc):
        raise SystemExit(f"No {args.doc}: run ./gradlew :www-server:llmsContent")
    doc = open(args.doc, encoding="utf-8").read()
    version = args.version or re.search(r"org\.molap:molap:([\w.-]+)", doc)[1]
    kotlin = re.search(r"^kotlinVersion=(\S+)", open(os.path.join(ROOT, "gradle.properties"), encoding="utf-8").read(), re.M)[1]
    jobs = []
    for model in args.models:
        if not args.again:
            shutil.rmtree(os.path.join(BUILD, model), ignore_errors=True)
            os.makedirs(os.path.join(BUILD, model))
        for name, tasks, parts in (("t", T, 5), ("u", U, 3)):
            for k in range(parts):
                text = "\n\n".join(f"### {i} ({l})\nSignature: `{s}`\n{d}" for i, l, s, d in tasks[k::parts])
                jobs.append((model, name + str(k), RULES.replace("{version}", version) + "\n" + text))
        jobs.append((model, "questions", Q))
    answers, cost = {m: {} for m in args.models}, 0
    with ThreadPoolExecutor(8) as pool:
        for model, name, text, c in pool.map(lambda j: saved(*j) if args.again else ask(*j, None if args.no_doc else doc), jobs):
            cost += c
            for m in re.finditer(r"###\s*([tu]\d\d)[^\n]*\n+```\w+\n(.*?)```", text, re.S):
                answers[model][m[1]] = m[2]
    with ThreadPoolExecutor(2) as pool:
        judged = list(pool.map(lambda m: judge(m, answers[m], version, kotlin), args.models))
    print(f"MOLAP {version}, {'without' if args.no_doc else 'with'} the documentation, {cost:.2f} USD")
    for model, results in zip(args.models, judged):
        score = lambda tasks: f"{sum(results[t[0]][0] == 'ok' for t in tasks)} of {len(tasks)}"
        print(f"{model}: {score(T)}, and {score(U)} of the later tasks")
        for i, (verdict, detail) in sorted(results.items()):
            if verdict != "ok":
                print(f"  {i} {verdict}: {detail}")
    print(f"What they found missing in the documentation, and their answers to the questions: {BUILD}")
    for model in args.models:
        for name in sorted(os.listdir(os.path.join(BUILD, model))):
            if name.endswith(".md") and name != "questions.md":
                for note in re.findall(r"^NOTE .*", open(os.path.join(BUILD, model, name), encoding="utf-8").read(), re.M):
                    print(f"  {model} {note}")


if __name__ == "__main__":
    main()
