pluginManagement {
  repositories {
    mavenLocal()
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

include(":app")

include(":submodule")

include(":migration-consumer")

include(":migration-consumer-feature")

include(":shared")
