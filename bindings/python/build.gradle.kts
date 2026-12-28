/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

// molap, the Python package of MOLAP (bindings/python): wheel builds the pure wheel and the source distribution
// (with uv, else python3 -m build); platformWheels, with nativeEnabled=true, a wheel per platform holding its shared
// libmolap (tools/platform_wheels.py); testWheel installs the wheel of this machine into a virtual environment and runs
// the tests against the library inside it. All into build/dist.
//   ./gradlew :molap-python:platformWheels :molap-python:testWheel -PnativeEnabled=true

// The tools, found on the PATH of the build: a Gradle daemon started elsewhere (by the IDE) starts processes with its
// own PATH, which may not have them
val searchPath: String = System.getenv("PATH").orEmpty()
fun tool(name: String): String? = searchPath.split(File.pathSeparator).map { File(it, name) }.firstOrNull { it.canExecute() }?.path
val uv: String? = tool("uv")
val python: String = tool("python3") ?: "python3"

val dist = layout.buildDirectory.dir("dist")
val pure = layout.buildDirectory.dir("pure")

val wheel = tasks.register<Exec>("wheel") {
    group = "build"
    description = "Builds the pure wheel and the source distribution of molap into build/pure (without libmolap)"
    environment("PATH", searchPath)
    val out = pure.get().asFile
    doFirst { out.deleteRecursively() }
    if (uv != null) commandLine(uv, "build", "--out-dir", out.path) else commandLine(python, "-m", "build", "--outdir", out.path)
    inputs.dir("src")
    inputs.files("pyproject.toml", "README.md", "LICENSE", "NOTICE", "THIRD-PARTY-NOTICES.txt", "THIRD-PARTY-NOTICES-LIBRARIES.txt")
    outputs.dir(out)
}

// The platform of each Kotlin/Native target, as tools/platform_wheels.py and the archives of the R package name them,
// and the file of its shared library
val platforms = mapOf(
    "macosArm64" to ("darwin-arm64" to "libmolap.dylib"),
    "linuxX64" to ("linux-x86_64" to "libmolap.so"),
    "linuxArm64" to ("linux-aarch64" to "libmolap.so"),
    "mingwX64" to ("windows-x86_64" to "molap.dll"),
)
val api = project(":molap-api").layout.buildDirectory

if ((project.findProperty("nativeEnabled") as String?).toBoolean()) {
    val platformWheels = tasks.register<Exec>("platformWheels") {
        group = "build"
        description = "Builds a wheel of molap per platform, with its libmolap, and the source distribution into build/dist"
        dependsOn(wheel)
        platforms.keys.forEach { dependsOn(":molap-api:linkReleaseShared${it.replaceFirstChar(Char::uppercase)}") }
        environment("PATH", searchPath)
        val out = dist.get().asFile
        val from = pure.get().asFile
        val libraries = platforms.map { (target, platform) ->
            platform.first to api.file("bin/$target/releaseShared/${platform.second}").get().asFile
        }
        inputs.dir(from)
        inputs.files(libraries.map { it.second })
        inputs.file("tools/platform_wheels.py")
        outputs.dir(out)
        doFirst {
            out.deleteRecursively()
            out.mkdirs()
            from.listFiles { f -> f.name.endsWith(".tar.gz") }!!.forEach { it.copyTo(out.resolve(it.name)) }
        }
        // the pure wheel's name is known only once it is built
        argumentProviders.add(CommandLineArgumentProvider {
            val any = from.listFiles { f -> f.name.endsWith("-py3-none-any.whl") }!!.single()
            listOf("tools/platform_wheels.py", any.path, out.path) + libraries.map { (platform, file) -> "$platform=${file.path}" }
        })
        executable = python
    }

    tasks.register<Exec>("testWheel") {
        group = "verification"
        description = "Installs the wheel of this machine into build/venv and runs the tests with the libmolap inside it"
        dependsOn(platformWheels)
        environment("PATH", searchPath)
        // the library of the wheel, not one given or built in the repository
        environment.remove("MOLAP_LIB")
        val venv = layout.buildDirectory.dir("venv").get().asFile
        val out = dist.get().asFile
        val tests = layout.projectDirectory.dir("tests").asFile
        val os = System.getProperty("os.name").lowercase()
        val arch = System.getProperty("os.arch").lowercase()
        val suffix = when {
            os.startsWith("mac") -> "macosx_12_0_arm64"
            os.startsWith("windows") -> "win_amd64"
            arch == "aarch64" || arch == "arm64" -> "aarch64"
            else -> "x86_64"
        }
        // outside the repository, so that the library of the repository is not found instead (molap/_lib.py)
        workingDir = temporaryDir
        doFirst {
            val built = out.listFiles { f -> f.name.endsWith("$suffix.whl") }!!.single()
            venv.deleteRecursively()
            providers.exec { commandLine(uv ?: "uv", "venv", "--quiet", venv.path) }.result.get()
            providers.exec {
                environment("VIRTUAL_ENV", venv.path)
                commandLine(uv ?: "uv", "pip", "install", "--quiet", "${built.path}[test]")
            }.result.get()
        }
        commandLine(venv.resolve(if (os.startsWith("windows")) "Scripts/python.exe" else "bin/python").path, "-c",
            "import molap, pathlib, sys, pytest; print('molap', molap.version(), 'from', pathlib.Path(molap.__file__).parent); " +
                "sys.exit(pytest.main(['-q', '-p', 'no:cacheprovider', '--rootdir', '.', '${tests.path}']))")
    }
} else {
    tasks.register("platformWheels") {
        group = "build"
        description = "Needs -PnativeEnabled=true: the wheels per platform, with libmolap"
        doFirst { throw GradleException("The wheels per platform need libmolap: ./gradlew :molap-python:platformWheels -PnativeEnabled=true") }
    }
}
