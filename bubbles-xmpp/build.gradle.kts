plugins {
  `java-library`
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.detekt)
}

repositories {
  mavenLocal()
  mavenCentral()
}

dependencies {
  api(libs.bundles.jid)
  implementation(libs.bundles.xmpp)
  implementation(libs.bundles.serialization)
  implementation(libs.bundles.logging)
  implementation(libs.bundles.secrets)
  implementation(libs.bundles.coroutines)
  implementation(libs.bundles.storage)

  testImplementation(libs.bundles.testing)

  detektPlugins(libs.detekt.ktlint)
  detektPlugins(libs.compose.rules.detekt)
}

kotlin {
  jvmToolchain {
    languageVersion = JavaLanguageVersion.of(25)
    vendor = JvmVendorSpec.matching("JetBrains")
  }
}

detekt {
  buildUponDefaultConfig = true
  allRules = true
  config.setFrom(rootProject.layout.projectDirectory.file("config/detekt/detekt.yml"))
}

tasks.test {
  useJUnitPlatform()
}

tasks.jar {
  isReproducibleFileOrder = true
  isPreserveFileTimestamps = false
}
