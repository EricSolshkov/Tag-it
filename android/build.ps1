[CmdletBinding(DefaultParameterSetName='Local')]
param(
    [string]$Jdk = $env:JAVA_HOME,
    [string]$Tools = (Join-Path $env:TEMP 'Tag-it-android-portable-v1'),
    [Parameter(ParameterSetName='Local')]
    [string]$Keys = (Join-Path $env:LOCALAPPDATA 'Tag-it\signing'),
    [Parameter(ParameterSetName='CI')]
    [switch]$CI,
    [Parameter(ParameterSetName='Release')]
    [switch]$Release,
    [Parameter(ParameterSetName='Release')]
    [ValidateRange(1,2100000000)]
    [int]$VersionCode,
    [Parameter(ParameterSetName='Release')]
    [string]$VersionName,
    [Parameter(ParameterSetName='Verify')]
    [switch]$VerifyOnly
)
$ErrorActionPreference = 'Stop'
$Root = $PSScriptRoot
$Apk = Join-Path $Root 'Tag-it.apk'
if ($Release -and ([string]::IsNullOrWhiteSpace($env:TAGIT_KEYSTORE_BASE64) -or
                   [string]::IsNullOrWhiteSpace($env:TAGIT_KEYSTORE_PASSWORD))) {
    throw 'Release requires both TAGIT_KEYSTORE_BASE64 and TAGIT_KEYSTORE_PASSWORD.'
}
if(-not $Jdk) {
    $bin = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($bin) { $Jdk = Split-Path (Split-Path $bin.Source) }
}
if (-not $Jdk -or -not (Test-Path -LiteralPath "$Jdk\bin\javac.exe")) {
    throw "Provide a JDK 17 path with -Jdk or JAVA_HOME."
}
function Invoke-TagItTool([string]$Exe, [string[]]$ArgList, [switch]$ReleaseSigning) {
    # Only the signer needs access to the release credentials.
    $storeData = $env:TAGIT_KEYSTORE_BASE64
    $password = $env:TAGIT_KEYSTORE_PASSWORD
    try {
        $env:TAGIT_KEYSTORE_PASSWORD = $null
        if ($ReleaseSigning) { $env:TAGIT_BUILD_PWD = $password }
        else { $env:TAGIT_KEYSTORE_BASE64 = $null }
        & $Exe @ArgList
        if ($LASTEXITCODE -ne 0) { throw "Tool failed ($LASTEXITCODE): $Exe" }
    } finally {
        if ($ReleaseSigning) { $env:TAGIT_BUILD_PWD = $null }
        $env:TAGIT_KEYSTORE_BASE64 = $storeData
        $env:TAGIT_KEYSTORE_PASSWORD = $password
    }
}
function New-TagItSigningKey([string]$Store) {
    $bytes = New-Object byte[] 32
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $env:TAGIT_BUILD_PWD = [Convert]::ToBase64String($bytes)
    Invoke-TagItTool "$Jdk\bin\keytool.exe" @('-genkeypair','-alias','tag-it','-keyalg','RSA','-keysize','3072','-validity','10000','-keystore',$Store,'-storetype','PKCS12','-storepass:env','TAGIT_BUILD_PWD','-dname','CN=Tag-it Local')
}
function Get-TagItTool([string]$File, [string]$Url, [string]$Hash) {
    $Target = Join-Path $Tools $File
    if (-not (Test-Path -LiteralPath $Target)) {
        Invoke-TagItTool 'curl.exe' @('-fsSL','--proto','=https','--proto-redir','=https','--retry','2','--max-time','240','--output',"$Target.pending",$Url)
        if ((Get-FileHash -LiteralPath "$Target.pending").Hash -ne $Hash) { throw "Download checksum mismatch: $File" }
        Move-Item -LiteralPath "$Target.pending" -Destination $Target
    }
    if ((Get-FileHash -LiteralPath $Target).Hash -ne $Hash) { throw "Bad checksum: $File" }
}
$Tools = (New-Item -ItemType Directory -Path $Tools -Force).FullName
$Keys = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Keys)
$Google = 'https://dl.google.com/dl/android/maven2/com/android/tools'
Get-TagItTool 'apksig.jar' "$Google/build/apksig/8.7.3/apksig-8.7.3.jar" 'C070ED1394629D74641AA0906F60B2FFA1EE77E6366A1F93437F59717B1AEB89'
$Java = "$Jdk\bin\java.exe"
if(-not $VerifyOnly) {
    Get-TagItTool 'aapt2.jar' "$Google/build/aapt2/8.7.3-12006047/aapt2-8.7.3-12006047-windows.jar" '9406AF8E4742DA01E4CE65773E23BDA40ED5F599917B38CACC261C9BA0952331'
    Get-TagItTool 'd8.jar' "$Google/r8/8.7.18/r8-8.7.18.jar" '58366F77067207C39A17D469DE7B05701D2877212A9C55201BCB0AF43E59E903'
    Get-TagItTool 'android.b64' 'https://android.googlesource.com/platform/prebuilts/sdk/+/refs/heads/main/35/public/android.jar?format=TEXT' '2983733EA44EC808D25CE4CFD64EB48FF32B0CF540921839C2043A0EE8E0B71F'
    $Build = Join-Path $Tools ('job-' + [guid]::NewGuid().ToString('N'))
    [void](New-Item -ItemType Directory -Path "$Build\classes","$Build\dex")
    $Platform = "$Build\android.jar"
    [IO.File]::WriteAllBytes($Platform,[Convert]::FromBase64String([IO.File]::ReadAllText("$Tools\android.b64")))
    if ((Get-FileHash -LiteralPath $Platform).Hash -ne 'EE568219AA3754977207A8FD849FDBF3A299658DD26DD0907D39CA830587F8AA') { throw 'Unexpected platform jar.' }
    Push-Location $Build
    try {
        Invoke-TagItTool "$Jdk\bin\jar.exe" @('xf',"$Tools\aapt2.jar",'aapt2.exe','NOTICE')
        Invoke-TagItTool "$Build\aapt2.exe" @('compile','--dir',"$Root\res",'-o','res.zip')
        $linkArgs = @('link','--manifest',"$Root\AndroidManifest.xml",'-I',$Platform,'--java','gen','-o','base.apk')
        if ($VersionCode -or $VersionName) {
            if (-not ($VersionCode -and $VersionName)) { throw 'Both version overrides are required.' }
            $linkArgs += @('--replace-version','--version-code',"$VersionCode",'--version-name',$VersionName)
        }
        Invoke-TagItTool "$Build\aapt2.exe" ($linkArgs + 'res.zip')
        $Sources = @(Get-ChildItem -Path "$Root\src","$Build\gen" -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
        Invoke-TagItTool "$Jdk\bin\javac.exe" (@('-encoding','UTF-8','--release','8','-classpath',$Platform,'-g:none','-d','classes') + $Sources)
        $CP = "$Build\classes;$Platform"
        Invoke-TagItTool "$Jdk\bin\javac.exe" @('-encoding','UTF-8','-cp',$CP,'-d','test',"$Root\tools\Check.java")
        Invoke-TagItTool $Java @('-cp',"$CP;$Build\test",'app.tagit.Check',$Build)
        Invoke-TagItTool 'python.exe' @("$Root\tools\check.py","$Build\wire.mime")
        Invoke-TagItTool "$Jdk\bin\jar.exe" @('cf','app.jar','-C','classes','.')
        Invoke-TagItTool $Java @('-cp',"$Tools\d8.jar",'com.android.tools.r8.D8','--min-api','26','--lib',$Platform,'--release','--output','dex','app.jar')
        Invoke-TagItTool 'python.exe' @("$Root\tools\pack.py",'base.apk','dex/classes.dex')

        if ($Release) {
            $Store = '-'
        } elseif ($CI) {
            $Store = "$Build\ci.p12"
            New-TagItSigningKey $Store
        } else {
            [void](New-Item -ItemType Directory -Path $Keys -Force)
            $Store = "$Keys\tag-it.p12"
            $Pass = "$Keys\signing.dpapi"
            if ((Test-Path -LiteralPath $Store) -ne (Test-Path -LiteralPath $Pass)) { throw 'Signing files incomplete. Restore both original files.' }
            if (-not (Test-Path -LiteralPath $Store)) {
                New-TagItSigningKey $Store
                $sealed = ConvertTo-SecureString $env:TAGIT_BUILD_PWD -AsPlainText -Force | ConvertFrom-SecureString
                Set-Content -LiteralPath $Pass -Value $sealed -Encoding ASCII
            } else {
                $sealed = Get-Content -LiteralPath $Pass | ConvertTo-SecureString
                $env:TAGIT_BUILD_PWD = [System.Net.NetworkCredential]::new('tag-it',$sealed).Password
            }
        }
        Invoke-TagItTool $Java @('-cp',"$Tools\apksig.jar","$Root\tools\Sign.java","$Build\signed.apk",$Store,"$Build\base.apk") -ReleaseSigning:$Release
        $env:TAGIT_BUILD_PWD = $null
        Invoke-TagItTool "$Build\aapt2.exe" @('dump','badging','signed.apk')
        Invoke-TagItTool 'python.exe' @("$Root\tools\pack.py",'signed.apk')
        Copy-Item -LiteralPath "$Build\signed.apk" -Destination $Apk -Force
    } finally {
        $env:TAGIT_BUILD_PWD = $null
        Pop-Location
        if ($CI -and (Test-Path -LiteralPath "$Build\ci.p12")) {
            Remove-Item -LiteralPath "$Build\ci.p12" -Force
        }
    }
}
Invoke-TagItTool $Java @('-cp',"$Tools\apksig.jar","$Root\tools\Sign.java",$Apk)
Get-FileHash -LiteralPath $Apk | Format-List
