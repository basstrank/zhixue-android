[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$sourceRoot = (Resolve-Path -LiteralPath $PSScriptRoot).Path
$projectRoot = $sourceRoot
$temporaryDrive = $null
$originalEnvironment = @{}
$toolchainVariables = @('JAVA_HOME', 'ANDROID_HOME', 'GRADLE_USER_HOME', 'ANDROID_USER_HOME')

foreach ($name in $toolchainVariables) {
    $originalEnvironment[$name] = [Environment]::GetEnvironmentVariable($name)
}

try {
    # The Windows Gradle test worker may misread a classpath containing non-ASCII paths.
    if ($sourceRoot -match '[^\x00-\x7F]') {
        $mounted = [IO.DriveInfo]::GetDrives().Name
        $letter = @('Z', 'Y', 'X', 'W', 'V') |
            Where-Object { ($_ + ':\') -notin $mounted } |
            Select-Object -First 1
        if (!$letter) { throw 'No free drive letter is available for the Android build.' }

        $candidate = $letter + ':'
        subst.exe $candidate $sourceRoot
        if ($LASTEXITCODE -ne 0) { throw 'Unable to create the temporary Android build drive.' }
        $temporaryDrive = $candidate
        $projectRoot = $candidate + '\'
    }

    $gradle = Join-Path $projectRoot 'gradlew.bat'
    $cache = Join-Path $projectRoot '.android-toolchain'
    $localGradle = Join-Path $cache 'gradle-8.11.1/bin/gradle.bat'

    if ((Test-Path -LiteralPath $localGradle) -and
        (Test-Path -LiteralPath (Join-Path $cache 'jdk/bin/java.exe')) -and
        (Test-Path -LiteralPath (Join-Path $cache 'sdk/platforms/android-35/android.jar'))) {
        $env:JAVA_HOME = Join-Path $cache 'jdk'
        $env:ANDROID_HOME = Join-Path $cache 'sdk'
        $env:GRADLE_USER_HOME = Join-Path $cache 'gradle-user-home'
        $env:ANDROID_USER_HOME = Join-Path $cache 'android-user-home'
        $gradle = $localGradle
    }

    Push-Location -LiteralPath $projectRoot
    try {
        & $gradle --console=plain --no-daemon --max-workers 4 :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
        if ($LASTEXITCODE -ne 0) { throw "Android build failed with exit code $LASTEXITCODE." }
    } finally {
        Pop-Location
    }
} finally {
    foreach ($name in $toolchainVariables) {
        [Environment]::SetEnvironmentVariable($name, $originalEnvironment[$name])
    }
    if ($temporaryDrive) { subst.exe $temporaryDrive /D }
}
