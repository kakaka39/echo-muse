param(
    [string]$BaseUrl,
    [string]$GistUrl,
    [string]$ApiKey,
    [ValidateSet('pcm', 'mp3', 'aac')]
    [string]$Format = 'pcm',
    [switch]$InterruptOnNewSentence,
    [switch]$DisableHalfDuplex,
    [string]$AdbPath
)

$ErrorActionPreference = 'Stop'

$adb = $null
if ($AdbPath) {
    if (-not (Test-Path -LiteralPath $AdbPath)) {
        throw "The specified adb was not found: $AdbPath"
    }
    $adb = (Resolve-Path -LiteralPath $AdbPath).Path
} else {
    $adbCmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($adbCmd) {
        $adb = $adbCmd.Source
    } else {
        $candidates = @(
            'C:\echo-unlock\platform-tools\adb.exe',
            $(if ($env:ANDROID_HOME) { Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe' }),
            $(if ($env:ANDROID_SDK_ROOT) { Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe' }),
            $(if ($env:LOCALAPPDATA) { Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe' }),
            'C:\android-sdk\platform-tools\adb.exe'
        ) | Where-Object { $_ -and (Test-Path -LiteralPath $_) }
        $adb = $candidates | Select-Object -First 1
    }
}
if (-not $adb) {
    throw "adb.exe was not found. Specify its path with -AdbPath."
}

$extras = @()
if ($PSBoundParameters.ContainsKey('BaseUrl')) {
    $u = $BaseUrl.Trim().TrimEnd('/')
    if ($u -ne '' -and $u -notmatch '^https://') { throw "BaseUrl must start with https://" }
    $extras += "--es base_url '$u'"
}
if ($PSBoundParameters.ContainsKey('GistUrl')) {
    $g = $GistUrl.Trim().TrimEnd('/')
    if ($g -ne '' -and $g -notmatch '^https://') { throw "GistUrl must start with https://" }
    $extras += "--es gist_url '$g'"
}
if ($PSBoundParameters.ContainsKey('ApiKey')) {
    $k = $ApiKey.Trim()
    $extras += "--es api_key '$k'"
}
$extras += "--es format '$Format'"
$extras += "--ez interrupt $($InterruptOnNewSentence.IsPresent.ToString().ToLower())"
$extras += "--ez half_duplex $(( -not $DisableHalfDuplex.IsPresent ).ToString().ToLower())"

Write-Host "Sending Irodori TTS settings to Echo Muse on the Echo Show 5..."
$cmd = "am broadcast --include-stopped-packages -a jp.nuits.echomuse.ACTION_SET_IRODORI_TTS -n jp.nuits.echomuse/.service.AdminCommandReceiver $($extras -join ' ')"
$out = (& $adb shell $cmd) -join "`n"
Write-Host $out
if ($out -notmatch 'result=0' -or $out -notmatch 'data="OK:') {
    throw "Failed to update Irodori TTS settings: $out"
}
