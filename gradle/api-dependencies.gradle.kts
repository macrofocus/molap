/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
import kotlin.metadata.KmProperty
import kotlin.metadata.Visibility
import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.jvm.fieldSignature
import kotlin.metadata.jvm.getterSignature
import kotlin.metadata.jvm.setterSignature
import kotlin.metadata.jvm.signature
import kotlin.metadata.visibility

// checkApiDependencies, applied to every module that publishes by the root build.gradle.kts: the
// libraries whose types are in the public API of a module's JVM jar must be api dependencies, or its users cannot
// compile against it (the published metadata lists the implementation ones for run time only). It reads the classes of
// the jar: the public and protected members of the public classes and their supertypes (generic signatures included),
// what Kotlin keeps internal left out (by the Kotlin metadata of each class), maps each type to the jar of the compile
// classpath holding it, and fails when that library is not on the compile classpath of a user of the module (its api
// dependencies, transitively). Part of `check`; -PapiDependencies=warn only reports. A module names the libraries that
// the runtime it runs in provides, compileOnly, in `extra["apiDependenciesProvided"]` (group:name), e.g. the API of the
// Jupyter kernel, which a notebook has without the module declaring it.

buildscript {
    repositories {
        mavenCentral()
    }
    dependencies {
        classpath("org.ow2.asm:asm:9.8")
        classpath("org.jetbrains.kotlin:kotlin-metadata-jvm:${providers.gradleProperty("kotlinVersion").get()}")
    }
}

/** A library of a classpath: its module (group:name) or project (its path). */
fun componentKey(id: org.gradle.api.artifacts.component.ComponentIdentifier): String = when (id) {
    is org.gradle.api.artifacts.component.ModuleComponentIdentifier -> "${id.group}:${id.module}"
    is org.gradle.api.artifacts.component.ProjectComponentIdentifier -> "project ${id.buildTreePath}"
    else -> id.displayName
}

/** The public API of the classes of a jar: for each class (internal name) referenced, where (a description). */
class ApiScanner(private val own: Set<String>) {
    val references = LinkedHashMap<String, String>()

    /** The public and protected members of a class, by the Kotlin metadata when it has some: null to take them all. */
    private class Visible(val classVisible: Boolean, val members: Set<String>?)

    private class ClassInfo(
        val name: String, val access: Int, val superName: String?, val interfaces: Array<String>?, val signature: String?,
        val methods: List<Triple<Int, String, Pair<String, String?>>>, val fields: List<Triple<Int, String, Pair<String, String?>>>,
        val metadata: Metadata?,
    )

    private val classes = HashMap<String, ClassInfo>()

    fun add(bytes: ByteArray) {
        val reader = org.objectweb.asm.ClassReader(bytes)
        val methods = ArrayList<Triple<Int, String, Pair<String, String?>>>()
        val fields = ArrayList<Triple<Int, String, Pair<String, String?>>>()
        var header: IntArray? = null
        var metadata: Metadata? = null
        var name = ""
        var access = 0
        var superName: String? = null
        var interfaces: Array<String>? = null
        var signature: String? = null
        reader.accept(object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
            override fun visit(version: Int, a: Int, n: String, s: String?, sup: String?, i: Array<String>?) {
                name = n; access = a; superName = sup; interfaces = i; signature = s
            }

            override fun visitInnerClass(n: String, outer: String?, inner: String?, a: Int) {
                // The access of a nested class is that of its InnerClasses entry (protected and private included)
                if (n == name) access = a
            }

            override fun visitMethod(a: Int, n: String, d: String, s: String?, e: Array<String>?): org.objectweb.asm.MethodVisitor? {
                methods += Triple(a, n, d to s)
                return null
            }

            override fun visitField(a: Int, n: String, d: String, s: String?, v: Any?): org.objectweb.asm.FieldVisitor? {
                fields += Triple(a, n, d to s)
                return null
            }

            override fun visitAnnotation(descriptor: String, visible: Boolean): org.objectweb.asm.AnnotationVisitor? {
                if (descriptor != "Lkotlin/Metadata;") return null
                val values = HashMap<String, Any?>()
                return object : org.objectweb.asm.AnnotationVisitor(org.objectweb.asm.Opcodes.ASM9) {
                    override fun visit(n: String?, v: Any?) { values[n!!] = v }
                    override fun visitArray(n: String): org.objectweb.asm.AnnotationVisitor {
                        val items = ArrayList<String>()
                        return object : org.objectweb.asm.AnnotationVisitor(org.objectweb.asm.Opcodes.ASM9) {
                            override fun visit(ignored: String?, v: Any?) { items += v as String }
                            override fun visitEnd() { values[n] = items.toTypedArray() }
                        }
                    }
                    override fun visitEnd() {
                        @Suppress("UNCHECKED_CAST")
                        metadata = Metadata(
                            kind = values["k"] as Int? ?: 1,
                            metadataVersion = values["mv"] as IntArray? ?: intArrayOf(),
                            data1 = values["d1"] as Array<String>? ?: emptyArray(),
                            data2 = values["d2"] as Array<String>? ?: emptyArray(),
                            extraString = values["xs"] as String? ?: "",
                            packageName = values["pn"] as String? ?: "",
                            extraInt = values["xi"] as Int? ?: 0,
                        )
                    }
                }
            }
        }, org.objectweb.asm.ClassReader.SKIP_CODE or org.objectweb.asm.ClassReader.SKIP_FRAMES)
        classes[name] = ClassInfo(name, access, superName, interfaces, signature, methods, fields, metadata)
    }

    private fun isPublic(access: Int) = access and (org.objectweb.asm.Opcodes.ACC_PUBLIC or org.objectweb.asm.Opcodes.ACC_PROTECTED) != 0

    private fun isApi(visibility: Visibility) = visibility == Visibility.PUBLIC || visibility == Visibility.PROTECTED

    /** The visibility of a class from its Kotlin metadata, its public members as name + descriptor. */
    private fun visible(info: ClassInfo): Visible {
        val data = info.metadata ?: return Visible(true, null)
        val members = HashSet<String>()
        fun addProperties(properties: List<KmProperty>) {
            for (p in properties) {
                if (!isApi(p.visibility)) continue
                p.getterSignature?.let { members += it.toString() }
                p.setterSignature?.let { members += it.toString() }
                p.fieldSignature?.let { members += "field " + it.name }
            }
        }
        return when (val km = runCatching { KotlinClassMetadata.readLenient(data) }.getOrNull()) {
            is KotlinClassMetadata.Class -> {
                val c = km.kmClass
                for (f in c.functions) if (isApi(f.visibility)) f.signature?.let { members += it.toString() }
                for (k in c.constructors) if (isApi(k.visibility)) k.signature?.let { members += it.toString() }
                addProperties(c.properties)
                Visible(isApi(c.visibility), members)
            }
            is KotlinClassMetadata.FileFacade -> {
                for (f in km.kmPackage.functions) if (isApi(f.visibility)) f.signature?.let { members += it.toString() }
                addProperties(km.kmPackage.properties)
                Visible(true, members)
            }
            is KotlinClassMetadata.MultiFileClassPart -> {
                for (f in km.kmPackage.functions) if (isApi(f.visibility)) f.signature?.let { members += it.toString() }
                addProperties(km.kmPackage.properties)
                Visible(true, members)
            }
            // Lambdas, the DefaultImpls of interfaces, WhenMappings: not of the API
            is KotlinClassMetadata.SyntheticClass -> Visible(false, emptySet())
            // The facade of a multi-file class: its parts hold the declarations
            else -> Visible(true, null)
        }
    }

    private val effective = HashMap<String, Boolean>()

    /** Whether a class can be named by a user: public (or protected), as are the classes it is nested in. */
    private fun accessible(name: String): Boolean = effective.getOrPut(name) {
        val info = classes[name] ?: return@getOrPut true
        if (!isPublic(info.access) || info.access and org.objectweb.asm.Opcodes.ACC_SYNTHETIC != 0) return@getOrPut false
        if (!visible(info).classVisible) return@getOrPut false
        val outer = name.substringBeforeLast('$', "")
        outer.isEmpty() || outer !in classes || accessible(outer)
    }

    /** Scans the classes added: [references] then holds the classes their API names. */
    fun scan() {
        for (info in classes.values.sortedBy { it.name }) {
            if (!accessible(info.name)) continue
            val members = visible(info).members
            val where = info.name.replace('/', '.')
            fun reference(descriptorOrSignature: String?, at: String) {
                if (descriptorOrSignature == null) return
                for (match in Regex("""L([^;<]+)""").findAll(descriptorOrSignature)) {
                    val type = match.groupValues[1]
                    if (type !in own && !references.containsKey(type)) references[type] = at
                }
            }
            info.superName?.let { if (it !in own && !references.containsKey(it)) references[it] = "$where (its superclass)" }
            info.interfaces?.forEach { if (it !in own && !references.containsKey(it)) references[it] = "$where (an interface of it)" }
            reference(info.signature, "$where (its generic supertypes)")
            for ((access, name, types) in info.methods) {
                if (!isPublic(access) || access and (org.objectweb.asm.Opcodes.ACC_SYNTHETIC or org.objectweb.asm.Opcodes.ACC_BRIDGE) != 0) continue
                // Kotlin's internal members are public with a mangled name (foo$molap)
                if ('$' in name && name != "<init>") continue
                if (members != null && "$name${types.first}" !in members) continue
                val at = "$where.${if (name == "<init>") "<init>" else name}${types.first}"
                reference(types.first, at)
                reference(types.second, at)
            }
            for ((access, name, types) in info.fields) {
                if (!isPublic(access) || access and org.objectweb.asm.Opcodes.ACC_SYNTHETIC != 0) continue
                if (members != null && "field $name" !in members) continue
                val at = "$where.$name"
                reference(types.first, at)
                reference(types.second, at)
            }
        }
    }
}

abstract class CheckApiDependencies : DefaultTask() {
    /** The jar of the module. */
    @get:InputFiles
    abstract val jar: ConfigurableFileCollection

    /** The compile classpath of the module, as files. */
    @get:InputFiles
    abstract val classpath: ConfigurableFileCollection

    /** The libraries of [classpath], by file. */
    @get:Internal
    abstract val classpathComponents: MapProperty<File, String>

    /** The libraries on the compile classpath of a user of the module: its api dependencies, transitively. */
    @get:Input
    abstract val apiComponents: SetProperty<String>

    /** Where each library of the compile classpath is declared, for the message. */
    @get:Input
    abstract val declarations: MapProperty<String, String>

    /** The libraries the runtime of the module provides (`extra["apiDependenciesProvided"]`), as group:name. */
    @get:Input
    abstract val provided: SetProperty<String>

    @get:Input
    abstract val warnOnly: Property<Boolean>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val own = HashSet<String>()
        val classBytes = ArrayList<ByteArray>()
        for (file in jar.files) java.util.zip.ZipFile(file).use { zip ->
            for (entry in zip.entries()) {
                if (!entry.name.endsWith(".class") || entry.name.startsWith("META-INF/")) continue
                own += entry.name.removeSuffix(".class")
                classBytes += zip.getInputStream(entry).readBytes()
            }
        }
        val scanner = ApiScanner(own)
        classBytes.forEach { scanner.add(it) }
        scanner.scan()
        // The library of each class of the compile classpath
        val owners = HashMap<String, String>()
        for ((file, component) in classpathComponents.get()) {
            if (file.isDirectory) {
                file.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.forEach { owners.putIfAbsent(it.relativeTo(file).path.removeSuffix(".class"), component) }
            } else if (file.isFile && file.name.endsWith(".jar")) {
                java.util.zip.ZipFile(file).use { zip -> for (e in zip.entries()) if (e.name.endsWith(".class")) owners.putIfAbsent(e.name.removeSuffix(".class").removePrefix("META-INF/versions/"), component) }
            }
        }
        val api = apiComponents.get()
        val missing = LinkedHashMap<String, MutableList<String>>()
        for ((type, at) in scanner.references) {
            val component = owners[type] ?: continue
            if (component in api || component in provided.get()) continue
            missing.getOrPut(component) { ArrayList() } += "${type.replace('/', '.')} in $at"
        }
        val text = if (missing.isEmpty()) "No library outside the api dependencies in the public API of ${jar.files.joinToString { it.name }}\n" else buildString {
            append("The public API of ${jar.files.joinToString { it.name }} names the types of libraries that are not api dependencies: ")
            append("its users cannot compile against it. Declare them with api (or make the declarations internal):\n")
            for ((component, uses) in missing) {
                val declared = declarations.get().let { it[component] ?: it["*:" + component.substringAfterLast(':')] }
                append("- $component (${declared ?: "not declared directly"}), ${uses.size} use(s), e.g.:\n")
                uses.take(5).forEach { append("    $it\n") }
            }
        }
        report.get().asFile.apply { parentFile.mkdirs(); writeText(text) }
        if (missing.isNotEmpty()) {
            if (warnOnly.get()) logger.warn(text) else throw GradleException(text)
        }
    }
}

/** The task of a JVM target: its jar, its compile classpath and the configuration its api dependencies are published by. */
fun registerCheck(taskName: String, jarTask: String, compileClasspath: Configuration, apiElements: Configuration) {
    // The compile classpath of a user: the dependencies of the published api, resolved as the module resolves its own
    val userClasspath = configurations.create("${taskName}Classpath") {
        isCanBeConsumed = false
        isCanBeResolved = true
        isVisible = false
        extendsFrom(*apiElements.extendsFrom.toTypedArray())
        attributes {
            for (key in compileClasspath.attributes.keySet()) {
                @Suppress("UNCHECKED_CAST")
                attribute(key as Attribute<Any>, compileClasspath.attributes.getAttribute(key)!!)
            }
        }
    }
    val compileArtifacts = compileClasspath.incoming.artifactView { lenient(true) }.artifacts
    val userArtifacts = userClasspath.incoming.artifactView { lenient(true) }.artifacts
    val task = tasks.register<CheckApiDependencies>(taskName) {
        group = "verification"
        description = "Checks that the libraries whose types are in the public API of ${jarTask}'s jar are api dependencies"
        jar.from(tasks.named(jarTask))
        classpath.from(compileArtifacts.artifactFiles)
        classpathComponents.set(compileArtifacts.resolvedArtifacts.map { artifacts -> artifacts.associate { it.file to componentKey(it.id.componentIdentifier) } })
        val self = "project ${project.buildTreePath}"
        apiComponents.set(userArtifacts.resolvedArtifacts.map { artifacts -> artifacts.map { componentKey(it.id.componentIdentifier) }.toSet() + self })
        declarations.set(project.provider {
            val result = HashMap<String, String>()
            for (configuration in project.configurations) for (dependency in configuration.dependencies) {
                val key = when (dependency) {
                    is ProjectDependency -> "project ${dependency.path}"
                    else -> "${dependency.group}:${dependency.name}"
                }
                result.merge(key, configuration.name) { a, b -> if (b in a.split(", ")) a else "$a, $b" }
            }
            // The artifact of a platform (kts-core-jvm) stands for its module (kts-core), and a project (:kts-core) for
            // its artifact when it is substituted (a submodule not checked out)
            for (key in result.keys.toList()) {
                val name = key.substringAfterLast(':').removePrefix("project ")
                for (suffix in listOf("", "-jvm", "-android", "-desktop")) {
                    result.putIfAbsent(key + suffix, result.getValue(key))
                    result.putIfAbsent("*:$name$suffix", result.getValue(key))
                }
            }
            result
        })
        provided.set(project.provider {
            @Suppress("UNCHECKED_CAST")
            (project.extensions.extraProperties.properties["apiDependenciesProvided"] as Collection<String>?)?.toSet() ?: emptySet()
        })
        warnOnly.set(providers.gradleProperty("apiDependencies").map { it == "warn" }.orElse(false))
        report.set(layout.buildDirectory.file("reports/api-dependencies/$taskName.txt"))
    }
    tasks.matching { it.name == "check" }.configureEach { dependsOn(task) }
}

val aggregate = tasks.register("checkApiDependencies") {
    group = "verification"
    description = "Checks that the libraries whose types are in the public API of the JVM jars are api dependencies"
}

// The JVM targets of Kotlin Multiplatform (their apiElements of the platform type jvm, as jvmApiElements and jvmJar), or
// the main jar of a Java or Kotlin JVM project: told by their configurations, the Kotlin plugin not being visible here
afterEvaluate {
    val platformType = "org.jetbrains.kotlin.platform.type"
    val targets = configurations.names.filter { it.endsWith("ApiElements") && it != "apiElements" }.mapNotNull { name ->
        val target = name.removeSuffix("ApiElements")
        val apiElements = configurations.getByName(name)
        val platform = apiElements.attributes.keySet().firstOrNull { it.name == platformType }?.let { apiElements.attributes.getAttribute(it)?.toString() }
        val compileClasspath = configurations.findByName("${target}CompileClasspath")
        if (platform == "jvm" && compileClasspath != null && tasks.names.contains("${target}Jar")) Triple(target, apiElements, compileClasspath) else null
    }
    for ((target, apiElements, compileClasspath) in targets) {
        val name = "checkApiDependencies${target.replaceFirstChar { it.uppercase() }}"
        registerCheck(name, "${target}Jar", compileClasspath, apiElements)
        aggregate.configure { dependsOn(name) }
    }
    if (targets.isEmpty() && plugins.hasPlugin("java") && configurations.findByName("apiElements") != null) {
        registerCheck("checkApiDependenciesJvm", "jar", configurations.getByName("compileClasspath"), configurations.getByName("apiElements"))
        aggregate.configure { dependsOn("checkApiDependenciesJvm") }
    }
}
