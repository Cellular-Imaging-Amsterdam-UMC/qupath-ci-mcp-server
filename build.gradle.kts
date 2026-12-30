plugins { java }
group = "nl.amsterdamumc"
version = "0.1.5"
java { toolchain.languageVersion.set(JavaLanguageVersion.of(25)) }
repositories { mavenCentral(); maven("https://maven.scijava.org/content/repositories/releases") }
dependencies {
    val local = providers.gradleProperty("qupathAppDir")
    if (local.isPresent) compileOnly(fileTree(local.get()) { include("*.jar") })
    else {
        compileOnly("io.github.qupath:qupath-gui-fx:0.7.0")
        compileOnly("com.google.code.gson:gson:2.13.2")
        compileOnly("org.slf4j:slf4j-api:2.0.17")
        compileOnly("org.openjfx:javafx-web:25.0.2:linux")
        for (module in listOf("base", "graphics", "controls"))
            compileOnly("org.openjfx:javafx-$module:25.0.2:linux")
    }
}
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
tasks.jar { manifest.attributes("Implementation-Version" to project.version); from("LICENSE") { into("META-INF") } }

val skillCheck = sourceSets.create("skillCheck") {
    compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
}
tasks.register<JavaExec>("checkSkills") {
    group = "verification"
    description = "Compare the MCP skill registry and resources with the installed CI JARs"
    mainClass.set("qupath.ext.cimcp.SkillRegistryTest")
    classpath = skillCheck.output + skillCheck.compileClasspath
    val extensions = providers.gradleProperty("ciExtensions")
    doFirst {
        val dir = file(extensions.get())
        require(dir.isDirectory) { "Set -PciExtensions to the CI extension directory" }
        classpath += fileTree(dir) { include("qupath-ci-*.jar") }
        args(dir.absolutePath)
    }
}
