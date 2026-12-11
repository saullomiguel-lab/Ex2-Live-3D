// Overlay de sistema só para o emulador: barras do Android com a espessura das da central
// (status 70 px em cima, barra de baixo 112 px, em 1920×1080). Só medidas: a aparência é a do emulador.
// Gera com: .\build.ps1 -Barras  →  dist\EX2-Barras-<versão>.apk  (o emu.ps1 instala e liga)
plugins {
    id("com.android.application")
}

android {
    namespace = "br.com.ex2.barras"
    compileSdk = 37

    defaultConfig {
        applicationId = "br.com.ex2.barras"
        minSdk = 28
        targetSdk = 28
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = null
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}
