<#
 Organizes the project files into the exact Android/Gradle folder structure.
 Put ALL the files (flat, in one folder, with the names listed below) next to this script and run:
     organize-project.bat            (or)   powershell -ExecutionPolicy Bypass -File organize-project.ps1
 Optional:  -Source <folder with flat files>  -Dest <output folder>

 Flat names that differ from their final name:
   app-build.gradle  -> app/build.gradle
   gitignore.txt     -> .gitignore
   build-apk.yml     -> .github/workflows/build-apk.yml
#>
param(
    [string]$Source = (Get-Location).Path,
    [string]$Dest   = (Join-Path (Get-Location).Path "BtKeyboardMouse")
)

$kt  = "app/src/main/java/com/example/btkeyboard"
$res = "app/src/main/res"

$map = [ordered]@{
    "settings.gradle"             = "settings.gradle"
    "build.gradle"                = "build.gradle"
    "gradle.properties"           = "gradle.properties"
    "gitignore.txt"               = ".gitignore"
    "app-build.gradle"            = "app/build.gradle"
    "proguard-rules.pro"          = "app/proguard-rules.pro"
    "AndroidManifest.xml"         = "app/src/main/AndroidManifest.xml"
    "MainActivity.kt"             = "$kt/MainActivity.kt"
    "HidController.kt"            = "$kt/HidController.kt"
    "HidDescriptor.kt"            = "$kt/HidDescriptor.kt"
    "AsciiToHid.kt"               = "$kt/AsciiToHid.kt"
    "ModifierState.kt"            = "$kt/ModifierState.kt"
    "Permissions.kt"              = "$kt/Permissions.kt"
    "DeviceAdapter.kt"            = "$kt/DeviceAdapter.kt"
    "KeyCaptureEditText.kt"       = "$kt/KeyCaptureEditText.kt"
    "TouchpadView.kt"             = "$kt/TouchpadView.kt"
    "RepeatTouchListener.kt"      = "$kt/RepeatTouchListener.kt"
    "activity_main.xml"           = "$res/layout/activity_main.xml"
    "item_device.xml"             = "$res/layout/item_device.xml"
    "strings.xml"                 = "$res/values/strings.xml"
    "colors.xml"                  = "$res/values/colors.xml"
    "themes.xml"                  = "$res/values/themes.xml"
    "touchpad_bg.xml"             = "$res/drawable/touchpad_bg.xml"
    "ic_launcher_foreground.xml"  = "$res/drawable/ic_launcher_foreground.xml"
    "ic_launcher.xml"             = "$res/mipmap-anydpi-v26/ic_launcher.xml"
    "ic_launcher_round.xml"       = "$res/mipmap-anydpi-v26/ic_launcher_round.xml"
    "build-apk.yml"               = ".github/workflows/build-apk.yml"
}

$missing = @()
foreach ($name in $map.Keys) {
    $src = Join-Path $Source $name
    $dst = Join-Path $Dest $map[$name]
    if (Test-Path $src) {
        New-Item -ItemType Directory -Force -Path (Split-Path $dst -Parent) | Out-Null
        Copy-Item $src $dst -Force
        Write-Host "OK       $($map[$name])"
    } else {
        $missing += $name
        Write-Host "MISSING  $name" -ForegroundColor Yellow
    }
}

Write-Host ""
if ($missing.Count -eq 0) {
    Write-Host "All files placed in: $Dest" -ForegroundColor Green
    Write-Host "Next:  cd `"$Dest`"; git init; git add .; git commit -m init; push to GitHub,"
    Write-Host "       then Actions > Build APK > download artifact 'BtKeyboardMouse-debug-apk'."
} else {
    Write-Host "$($missing.Count) file(s) missing - copy them next to this script and run again." -ForegroundColor Red
}
