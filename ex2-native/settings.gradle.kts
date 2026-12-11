pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "EX2Live3D"
include(":app")
// sonda do espelhamento (CarPlay/Android Auto da central): APK de teste à parte (.\build.ps1 -Probe)
include(":probe")
// réplica da tela inicial da central, só para o emulador (build.ps1 -Inicio)
include(":inicio")
// barras do Android com a espessura das da central, só para o emulador (build.ps1 -Barras)
include(":barras")
