# Estudely Ark: check that this copy is genuine and undamaged (Windows 10 and 11).
# Run it by double-clicking Verify.bat.
#
# 1. Checks MANIFEST.tsv was signed by the Estudely Ark project key (uses ssh-keygen, part of Windows' OpenSSH client).
# 2. Checks every file you have against the size and SHA-256 fingerprint in MANIFEST.tsv.
#    Modules you chose not to download are listed as "not downloaded", which is fine.
#
# IMPORTANT: compare the key fingerprint printed below with the one published OUTSIDE this pack
# (project page, the message you got the pack from, or the printed card). A forged pack can include a forged key.

param([switch]$Hindi)
$ErrorActionPreference = 'Continue'
function Say($en, $hi) {
  Write-Host $en
  if ($Hindi) { Write-Host $hi }
}
Set-Location -LiteralPath $PSScriptRoot
$NS = 'estudely-ark'
$SIGNER = 'estudely-ark-release'
$signature = 'unchecked'

foreach ($f in 'MANIFEST.tsv', 'MANIFEST.tsv.sig', 'KEYS\allowed_signers') {
  if (-not (Test-Path -LiteralPath $f)) {
    Say "$f is missing. Download the top-level files too." 'मुख्य फ़ोल्डर की फ़ाइलें और KEYS भी डाउनलोड करें।'
    exit 2
  }
}

$ssh = Get-Command ssh-keygen.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Path
if (-not $ssh -and (Test-Path "$env:WINDIR\System32\OpenSSH\ssh-keygen.exe")) {
  $ssh = "$env:WINDIR\System32\OpenSSH\ssh-keygen.exe"
}

$parts = ([string](Get-Content -LiteralPath 'KEYS\allowed_signers' -Raw)).Trim() -split '\s+'
$fingerprint = $null
if ($parts.Count -eq 4 -and $parts[2] -eq 'ssh-ed25519') {
  $digest = [Security.Cryptography.SHA256]::Create()
  try {
    $bytes = [Convert]::FromBase64String($parts[3])
    $fingerprint = 'SHA256:' + [Convert]::ToBase64String($digest.ComputeHash($bytes)).TrimEnd('=')
  } catch { Write-Host 'Cannot decode the signing key.' } finally { $digest.Dispose() }
}
Say "Signing key (compare with a trusted fingerprint outside this pack): $fingerprint" 'इस कुंजी का फ़िंगरप्रिंट पैक के बाहर किसी भरोसेमंद स्रोत से मिलाएँ।'
if ($ssh -and $fingerprint) {
  # cmd redirects the original manifest bytes to ssh-keygen and captures its diagnostics.
  $details = cmd /d /c "`"$ssh`" -Y verify -f KEYS\allowed_signers -I $SIGNER -n $NS -s MANIFEST.tsv.sig < MANIFEST.tsv 2>&1"
  if ($LASTEXITCODE -eq 0) {
    $signature = 'good'
    Say 'Signature: GOOD (matches the supplied key).' 'हस्ताक्षर दी गई कुंजी से मेल खाते हैं।'
  } elseif (($details -join "`n").Contains('Could not verify signature.')) {
    $signature = 'bad'
    Say 'Signature: BAD. Do not trust this copy.' 'हस्ताक्षर गलत हैं। इस प्रति पर भरोसा न करें।'
  }
}
if ($signature -eq 'unchecked') {
  Say 'Signature: could not check. Check the key file and "OpenSSH Client" under Settings > Optional features. File checks below still run.' 'हस्ताक्षर की जाँच नहीं हो सकी। कुंजी और OpenSSH जाँचें। फ़ाइलों की जाँच जारी है।'
}
Write-Host ''
$ErrorActionPreference = 'Stop'
Say 'Checking file sizes...' 'फ़ाइलों के आकार की जाँच हो रही है…'

$listed = @{'MANIFEST.tsv' = 1; 'MANIFEST.tsv.sig' = 1; 'KEYS/allowed_signers' = 1}
$ok = 0; $bad = 0; $missing = 0; $omitted = 0
$files = [Collections.Generic.Queue[object]]::new()
foreach ($line in Get-Content -LiteralPath 'MANIFEST.tsv' -Encoding UTF8) {
  if ($line -eq '' -or $line.StartsWith('#')) { continue }
  $c = $line -split "`t"
  if ($c.Count -ne 3 -or !$c[0] -or $c[0] -match '(^/|[:\\]|(^|/)\.\.(/|$))' -or
      $c[1] -notmatch '^\d+$' -or $c[2] -notmatch '^[0-9a-f]{64}$') {
    Say 'Invalid MANIFEST.tsv.' 'MANIFEST.tsv का प्रारूप गलत है।'
    exit 1
  }
  $listed[$c[0]] = 1
  $path = $c[0] -replace '/', '\'
  if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
    $parent = [IO.Path]::GetDirectoryName($path)
    if ($parent -and !(Test-Path -LiteralPath $parent -PathType Container)) { $omitted++ }
    else { $missing++; Write-Host "MISSING (check your selection): $($c[0])" }
    continue
  }
  $item = Get-Item -LiteralPath $path -Force -ErrorAction Stop
  if ($item.Length.ToString() -ne $c[1]) {
    $bad++; Write-Host "DAMAGED OR CHANGED: $($c[0])" -ForegroundColor Red
    continue
  }
  $files.Enqueue(@{ Path = $item.FullName; Name = $c[0]; Expected = $c[2] })
}

# Windows PowerShell 5.1 lacks ForEach-Object -Parallel. Keep at most four
# hashes in flight and consume them as they finish, even behind a large model.
$total = $files.Count
Say "Checking $total files..." "$total फ़ाइलों की जाँच हो रही है…"
$pool = [RunspaceFactory]::CreateRunspacePool(1, 4)
$jobs = [Collections.ArrayList]::new()
try {
  $pool.Open()
  while ($files.Count -or $jobs.Count) {
    while ($files.Count -and $jobs.Count -lt 4) {
      $job = $files.Dequeue()
      $job.Shell = [PowerShell]::Create()
      $job.Shell.RunspacePool = $pool
      [void]$job.Shell.AddCommand('Get-FileHash').AddParameter('LiteralPath', $job.Path).AddParameter('Algorithm', 'SHA256')
      $job.Task = $job.Shell.BeginInvoke()
      [void]$jobs.Add($job)
    }
    $handles = [Threading.WaitHandle[]]@($jobs | ForEach-Object { $_.Task.AsyncWaitHandle })
    $index = [Threading.WaitHandle]::WaitAny($handles)
    $job = $jobs[$index]
    $result = $job.Shell.EndInvoke($job.Task)
    if (!$job.Shell.HadErrors -and $result.Count -eq 1 -and $result[0].Hash -eq $job.Expected) {
      $ok++
    } else {
      $bad++; Write-Host "DAMAGED OR CHANGED: $($job.Name)" -ForegroundColor Red
    }
    $job.Shell.Dispose()
    $jobs.RemoveAt($index)
    $done = $total - $files.Count - $jobs.Count
    Write-Progress -Activity 'Estudely Ark' -Status "$done / $total : $($job.Name)" -PercentComplete (100 * $done / $total)
  }
} finally {
  foreach ($job in $jobs) { $job.Shell.Dispose() }
  $pool.Dispose()
  Write-Progress -Activity 'Estudely Ark' -Completed
}

$extra = 0
foreach ($file in Get-ChildItem -LiteralPath $PSScriptRoot -File -Force -Recurse -ErrorAction Stop) {
  $relative = $file.FullName.Substring($PSScriptRoot.TrimEnd('\').Length + 1).Replace('\', '/')
  if (-not $listed.ContainsKey($relative)) {
    Write-Host "UNLISTED: $relative" -ForegroundColor Yellow
    $extra++
  }
}
Say "Files OK: $ok   Damaged/changed: $bad   Missing in present folders: $missing   Not downloaded: $omitted" "सही: $ok   खराब या बदली हुई: $bad   फ़ोल्डर में नहीं मिलीं: $missing   डाउनलोड नहीं की गईं: $omitted"
if ($bad -gt 0 -or $signature -eq 'bad') {
  Say 'RESULT: PROBLEM FOUND. Re-download the files listed above, or get the pack from another source.' 'समस्या मिली। ऊपर बताई गई फ़ाइलें फिर से डाउनलोड करें या भरोसेमंद स्रोत से नई प्रति लें।'
  exit 1
}
if ($ok -eq 0) {
  Say 'RESULT: No listed files were verified. Download the pack contents and try again.' 'सूची की कोई फ़ाइल नहीं मिली। पैक डाउनलोड करके फिर से जाँचें।'
  exit 1
}
if ($signature -eq 'unchecked') {
  Say 'RESULT: The files you have match the manifest, but the signature could not be checked. Authenticity is NOT confirmed.' 'फ़ाइलें सूची से मेल खाती हैं। हस्ताक्षर जाँचे बिना इनके स्रोत की पुष्टि नहीं हो सकती।'
  exit 3
}
Say 'RESULT: The listed files present are undamaged.' 'सूची में शामिल जो फ़ाइलें मिलीं, वे सही हैं।'
Say 'Authenticity: trust them only if the signing fingerprint matches a trusted source.' 'फ़िंगरप्रिंट भरोसेमंद स्रोत से मिलने पर ही इन फ़ाइलों पर भरोसा करें।'
if ($extra) { Say 'Unlisted files are unverified.' 'सूची से बाहर की फ़ाइलें नहीं जाँची गई हैं।' }
exit 0
