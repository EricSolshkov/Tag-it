# Produce a personal update only after verifying the APK built by this invocation.
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateRange(1,2099999000)]
    [int]$BuildNumber,
    [Parameter(Mandatory)]
    [ValidatePattern('^[0-9a-f]{40}$')]
    [string]$Commit,
    [Parameter(Mandatory)]
    [ValidatePattern('^[0-9a-f]{64}$')]
    [string]$CertificateSha256
)
$ErrorActionPreference = 'Stop'
$android = Split-Path $PSScriptRoot
[xml]$manifest = Get-Content -LiteralPath "$android\AndroidManifest.xml" -Raw -Encoding UTF8
$versionCode = 1000 + $BuildNumber
$versionName = "$($manifest.manifest.versionName)-dev.$BuildNumber"
if ($versionCode -le [int]$manifest.manifest.versionCode) { throw 'Update version code is too low.' }

& "$android\build.ps1" -Release -VersionCode $versionCode -VersionName $versionName |
    Tee-Object -Variable buildLog

# Check the aapt2 dump of the signed APK, not just the input manifest.
$identity = "package: name='app.tagit' versionCode='$versionCode' versionName='$versionName'"
if (-not ($buildLog | Where-Object { $_ -is [string] -and $_.StartsWith($identity) })) {
    throw 'The signed APK does not match the expected package and version.'
}
if ($buildLog -notcontains "Signature verified (v2 + v3). Certificate SHA-256: $CertificateSha256") {
    throw 'The signing certificate does not match the existing installation.'
}

$metadata = [ordered]@{
    package = 'app.tagit'
    channel = 'dev'
    versionName = $versionName
    versionCode = $versionCode
    commit = $Commit
    file = 'Tag-it.apk'
    sha256 = (Get-FileHash -LiteralPath "$android\Tag-it.apk" -Algorithm SHA256).Hash.ToLowerInvariant()
    certificateSha256 = $CertificateSha256.ToLowerInvariant()
}
$utf8 = [Text.UTF8Encoding]::new($false)
[IO.File]::WriteAllText("$android\latest.json", ($metadata | ConvertTo-Json) + [char]10, $utf8)
$jsonHash = (Get-FileHash -LiteralPath "$android\latest.json" -Algorithm SHA256).Hash.ToLowerInvariant()
$sums = "$($metadata.sha256)  Tag-it.apk" + [char]10 + "$jsonHash  latest.json" + [char]10
[IO.File]::WriteAllText("$android\SHA256SUMS", $sums, $utf8)
Write-Host "Verified $versionName ($versionCode) from commit $Commit"
