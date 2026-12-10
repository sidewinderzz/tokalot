// The keyboard's word engine on a plain JVM: the app's own sources and unit tests, plus the bench in src/.
plugins { kotlin("jvm") version "1.9.24"; application }
val app = rootDir.resolve("../../../app").canonicalPath
kotlin { jvmToolchain(21) }
sourceSets {
  main { kotlin.srcDirs("$app/src/main/java", "src"); java.srcDirs("gen", "stubs") }
  test { kotlin.srcDirs("$app/src/test/java"); resources.srcDirs("$app/src/test/resources") }
}
dependencies {
  compileOnly("org.robolectric:android-all:14-robolectric-10818077")
  testImplementation("org.robolectric:android-all:14-robolectric-10818077")
  testImplementation("junit:junit:4.13.2")
  testImplementation("org.json:json:20240303")
  implementation("org.json:json:20240303")
}
tasks.test { workingDir = file(app); maxHeapSize = "2g" }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> { kotlinOptions { jvmTarget = "17"; freeCompilerArgs += "-nowarn" } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
application { mainClass.set("com.tokalot.app.BenchKt") }
