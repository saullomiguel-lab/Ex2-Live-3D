// Sonda do espelhamento (CarPlay/Android Auto da central): APK de teste, separado do EX2 Live 3D.
// Gera com: .\build.ps1 -Probe  →  dist\EX2-Sonda-<versão>.apk
plugins {
    id("com.android.application")
}

android {
    namespace = "br.com.ex2.sonda"
    compileSdk = 37

    defaultConfig {
        applicationId = "br.com.ex2.sonda"
        minSdk = 28
        targetSdk = 28
        versionCode = 3
        versionName = "0.3"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // assinado depois com a chave de plataforma (build.ps1)
            signingConfig = null
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}
