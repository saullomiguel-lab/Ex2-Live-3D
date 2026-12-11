# Emulador de teste do EX2 Live 3D (imita a central: 1920x1080, densidade 160, barras com a espessura da central).
#   .\emu.ps1                  abre o emulador (se já não estiver aberto) e espera ficar pronto
#   .\emu.ps1 -Install         ... e instala o APK de emulador mais novo de dist\ e abre o app
#   .\emu.ps1 -Stop            fecha o emulador direito (salva o estado: a próxima abertura é rápida)
# Espaço igual ao da central (se os APKs existirem em dist\; gere com .\build.ps1 -Barras e -Inicio):
#   - EX2-Barras: overlay de sistema que deixa a barra de status com 70 px e a de baixo com 112 px.
#     Fica em /vendor/overlay, por isso o emulador sempre abre com -writable-system.
#   - EX2-Inicio: tela inicial com os 4 cartões da central (y 792…936), cada um abrindo um app.
#   Com isso o app em tela cheia recebe 1920x968, como na central. Sem modo imersivo.
# Por que existe: o PC tem pouca memória livre; abrir do zero toda vez, esperar sem limite e fechar
# à força deixavam o emulador travado ou sumindo.
param([switch]$Install, [switch]$Stop, [int]$TimeoutSec = 240, [string]$Avd = '')
# 'Continue': o adb escreve avisos normais no canal de erro ("daemon not running; starting now");
# com 'Stop' o PowerShell 5.1 tratava isso como falha. Erros de verdade usam throw abaixo.
$ErrorActionPreference = 'Continue'
$sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$emu = Join-Path $sdk 'emulator\emulator.exe'
# emulador da central: Android 9 sem Play Store, 1920x1080 deitado, 2 GB (o antigo, de celular com Play Store,
# exigia 4 GB e o processo passava de 6 GB). Para usar o antigo: .\emu.ps1 -Avd Medium_Phone_API_37.0
if (-not $Avd) { $Avd = 'EX2_Central_A9' }
$avd = $Avd

function Booted { try { ((& $adb shell getprop sys.boot_completed 2>$null) -join '').Trim() -eq '1' } catch { $false } }

if ($Stop) {
    if (Booted) { & $adb emu kill | Out-Null; Write-Host 'emulador fechado (estado salvo)' }
    else { Get-Process qemu-system*, emulator -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue; Write-Host 'emulador não respondia: encerrado' }
    exit 0
}

cmd /c "`"$adb`" start-server >nul 2>&1"
# ligado de verdade = sistema iniciado E o gerenciador de pacotes responde (já aconteceu de o
# sistema "cair" com o emulador aberto: aparecia ligado, mas nada instalava)
function Ready { (Booted) -and (((& $adb shell pm path android 2>$null) -join '') -match 'package:') }
if (-not (Ready)) {
    # processo pendurado (sem resposta ao adb): encerra antes de abrir de novo
    $hung = Get-Process qemu-system*, emulator -ErrorAction SilentlyContinue
    if ($hung) { Write-Host 'emulador travado encontrado: encerrando'; $hung | Stop-Process -Force -ErrorAction SilentlyContinue; Start-Sleep 3 }
    $os = Get-CimInstance Win32_OperatingSystem
    $freeGb = [math]::Round($os.FreePhysicalMemory / 1MB, 1)
    Write-Host "memória livre: $freeGb GB"
    if ($freeGb -lt 2.5) { Write-Host 'AVISO: pouca memória livre; feche programas pesados se o emulador demorar' -ForegroundColor Yellow }
    # sempre do zero (sem carregar nem salvar estado): o estado salvo depois de fechamentos à força
    # voltava "pronto" em 9 s mas travado (nem comando simples respondia)
    # memória: sem '-memory' o emulador dava 4 GB ao Android (ignorando os 2 GB do AVD) e o processo passava de 6 GB;
    # o vídeo integrado usa a mesma RAM do PC, então sobrava ~0,5 GB e o 3D chegava a 'quebrar' (malhas amassadas)
    Start-Process $emu -ArgumentList '-avd', $avd, '-writable-system', '-no-boot-anim', '-no-snapshot-load', '-no-snapshot-save', '-no-audio', '-camera-back', 'none', '-camera-front', 'none', '-gpu', 'host' -WindowStyle Minimized
    $t0 = Get-Date
    while (-not (Booted)) {
        if (((Get-Date) - $t0).TotalSeconds -gt $TimeoutSec) { throw "emulador não ficou pronto em $TimeoutSec s" }
        Start-Sleep 3
    }
    # pronto de verdade = o gerenciador de pacotes responde (senão a instalação fica presa)
    while (((& $adb shell pm path android 2>$null) -join '') -notmatch 'package:') {
        if (((Get-Date) - $t0).TotalSeconds -gt $TimeoutSec) { throw 'emulador ligou mas não responde' }
        Start-Sleep 3
    }
    Write-Host ("emulador pronto em {0:N0} s" -f ((Get-Date) - $t0).TotalSeconds)
}
& $adb shell wm size reset | Out-Null
& $adb shell wm density 160 | Out-Null
& $adb shell settings delete global policy_control | Out-Null
$dist = Join-Path $PSScriptRoot 'dist'

# barras da central: overlay em /vendor/overlay (só copia quando muda; o Android lê as medidas ao iniciar)
$barras = Get-ChildItem $dist -Filter 'EX2-Barras-*.apk' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($barras) {
    $want = (Get-FileHash $barras.FullName -Algorithm MD5).Hash.ToLower()
    $have = ((& $adb shell md5sum /vendor/overlay/EX2Barras/EX2Barras.apk 2>$null) -join '').Split(' ')[0]
    if ($have -ne $want) {
        Write-Host "instalando $($barras.Name) (barras com a espessura da central)"
        & $adb root | Out-Null; Start-Sleep 3; & $adb wait-for-device
        $rm = (& $adb remount 2>&1) -join ' '
        if ($rm -notmatch 'succeeded') {
            Write-Host 'AVISO: sistema não gravável (o emulador foi aberto sem -writable-system?). Feche com -Stop e abra de novo.' -ForegroundColor Yellow
        } else {
            & $adb shell mkdir -p /vendor/overlay/EX2Barras | Out-Null
            & $adb push $barras.FullName /vendor/overlay/EX2Barras/EX2Barras.apk | Out-Null
            & $adb shell chmod 755 /vendor/overlay/EX2Barras | Out-Null
            & $adb shell chmod 644 /vendor/overlay/EX2Barras/EX2Barras.apk | Out-Null
            # reinicia só o Android (não o emulador) para ele ler o overlay novo
            & $adb shell stop | Out-Null; & $adb shell start | Out-Null
            $t0 = Get-Date
            while (((& $adb shell cmd overlay list 2>$null) -join ' ') -notmatch 'br\.com\.ex2\.barras') {
                if (((Get-Date) - $t0).TotalSeconds -gt $TimeoutSec) { throw 'o Android não voltou depois de instalar as barras' }
                Start-Sleep 3
            }
            & $adb shell cmd overlay enable br.com.ex2.barras | Out-Null
            # a barra de baixo só pega a medida nova numa inicialização com o overlay já ligado
            & $adb shell stop | Out-Null; & $adb shell start | Out-Null
            $t0 = Get-Date
            while (((& $adb shell pm path android 2>$null) -join '') -notmatch 'package:') {
                if (((Get-Date) - $t0).TotalSeconds -gt $TimeoutSec) { throw 'o Android não voltou depois de ligar as barras' }
                Start-Sleep 3
            }
            Start-Sleep 5
        }
    }
    & $adb shell cmd overlay enable br.com.ex2.barras 2>$null | Out-Null
}

# tela inicial com os 4 cartões da central
$inicio = Get-ChildItem $dist -Filter 'EX2-Inicio-*.apk' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($inicio) {
    $ver = ((& $adb shell dumpsys package br.com.ex2.inicio 2>$null) -join "`n") -replace '(?s).*?versionName=(\S+).*', '$1'
    $apkVer = [regex]::Match($inicio.Name, 'EX2-Inicio-(.+)\.apk').Groups[1].Value
    if ($ver -ne $apkVer) {
        Write-Host "instalando $($inicio.Name) (tela inicial com os cartões da central)"
        & $adb install -r $inicio.FullName | Out-Null
    }
    & $adb shell pm enable br.com.ex2.inicio 2>$null | Out-Null
    & $adb shell cmd package set-home-activity br.com.ex2.inicio/.Home | Out-Null
    & $adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME 2>$null | Out-Null
}

if ($Install) {
    $apk = Get-ChildItem (Join-Path $PSScriptRoot 'dist') -Filter '*-emu.apk' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    Write-Host "instalando $($apk.Name)"
    & $adb shell am force-stop br.com.ex2.live3d | Out-Null
    & $adb install -r --abi x86_64 $apk.FullName
    if ($LASTEXITCODE -ne 0) { throw 'instalação falhou' }
    & $adb shell am start -n br.com.ex2.live3d/.MainActivity | Out-Null
    Write-Host 'app aberto'
}
