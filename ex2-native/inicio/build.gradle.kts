// Tela inicial de teste para o emulador: os 4 cartões do launcher da central (Flyme Auto, 1920×1080) nas
// mesmas posições, cada um abrindo um app. Junto com o overlay EX2 Barras dá ao emulador o espaço livre do
// carro para testar o papel de parede. Não vai para o carro.
// Gera com: .\build.ps1 -Inicio  →  dist\EX2-Inicio-<versão>.apk  (o emu.ps1 instala e deixa como tela inicial)
plugins {
    id("com.android.application")
}

android {
    namespace = "br.com.ex2.inicio"
    compileSdk = 37

    defaultConfig {
        applicationId = "br.com.ex2.inicio"
        minSdk = 28
        targetSdk = 28
        versionCode = 2
        versionName = "2.0"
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
