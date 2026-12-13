# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
#
# Helper script (Windows PowerShell) to generate a private release keystore,
# extract its SHA-256 fingerprint for IntegrityChecker, and print Base64 for
# GitHub Actions Secrets (KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD).

param(
    [string]$KeystorePath = "droiddeb-release.jks",
    [string]$Alias = "droiddeb"
)

$ErrorActionPreference = "Stop"

if (-not (Get-Command keytool -ErrorAction SilentlyContinue)) {
    Write-Error "keytool not found in PATH. Install JDK 17+ or use Android Studio JBR keytool."
    exit 1
}

if (Test-Path $KeystorePath) {
    Write-Error "Keystore already exists at $KeystorePath. Refusing to overwrite."
    exit 1
}

$storePass = Read-Host -Prompt "Enter a strong keystore password" -AsSecureString
$storePassPlain = [Runtime.InteropServices.Marshal]::PtrToStringAuto(
    [Runtime.InteropServices.Marshal]::SecureStringToBSTR($storePass)
)

& keytool -genkeypair -v `
    -keystore $KeystorePath `
    -keyalg RSA `
    -keysize 4096 `
    -validity 10000 `
    -alias $Alias `
    -storepass $storePassPlain `
    -keypass $storePassPlain `
    -dname "CN=Muhammad Slamet Ridho Novianto, OU=DroidDeb, O=DroidDeb, C=ID"

$listOutput = & keytool -list -v -keystore $KeystorePath -alias $Alias -storepass $storePassPlain
$shaLine = ($listOutput | Select-String "SHA256:").Line
$sha256 = ($shaLine -replace ".*SHA256:\s*", "" -replace ":", "").Trim().ToUpper()

$b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path $KeystorePath)))

Write-Output ""
Write-Output "=== Release Keystore Ready (KEEP PRIVATE — DO NOT COMMIT) ==="
Write-Output "Keystore File        : $KeystorePath"
Write-Output "KEY_ALIAS            : $Alias"
Write-Output "EXPECTED_CERT_SHA256 : $sha256"
Write-Output ""
Write-Output "GitHub Actions Secrets to configure:"
Write-Output "  1. KEYSTORE_BASE64      = (saved to keystore.base64.txt - delete after copying)"
Write-Output "  2. KEYSTORE_PASSWORD    = <your password>"
Write-Output "  3. KEY_ALIAS            = $Alias"
Write-Output "  4. KEY_PASSWORD         = <your password>"
Write-Output "  5. EXPECTED_CERT_SHA256 = $sha256"

Set-Content -Path "keystore.base64.txt" -Value $b64 -NoNewline
Write-Output ""
Write-Output "Base64 written to keystore.base64.txt (remember to delete it after adding to GitHub Secrets)."
