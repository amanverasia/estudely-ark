# Launched by Start-Library.bat on Windows 10 and 11.
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$libPort = if ($env:LIB_PORT) { [int]$env:LIB_PORT } else { 8470 }
$filePort = if ($env:FILE_PORT) { [int]$env:FILE_PORT } else { 8471 }
$aiPort = if ($env:AI_PORT) { [int]$env:AI_PORT } else { 8472 }
foreach ($port in $libPort,$filePort,$aiPort) {
  if ($port -lt 1 -or $port -gt 65535) { throw "Invalid port: $port" }
}
$kiwixAddr = if ($env:SHARE_LIBRARY) { 'ipv4' } else { '127.0.0.1' }
$fileAddr = if ($env:SHARE_LIBRARY) { '0.0.0.0' } else { '127.0.0.1' }
$kiwix = 'Shared-Readers\kiwix-serve\windows-x64\kiwix-serve.exe'
$mini = 'Shared-Readers\miniserve\windows-x64\miniserve.exe'
$servers = @()
function Test-Ready($url) {
  $request = [Net.WebRequest]::Create($url)
  $request.Proxy = $null
  $request.Timeout = 1000
  $request.AllowAutoRedirect = $false
  try {
    $response = $request.GetResponse()
    $response.Close()
    return $true
  } catch [Net.WebException] {
    if ($_.Exception.Response) { $_.Exception.Response.Close() }
    return $false
  }
}
try {
  if (!(Test-Path -LiteralPath $mini) -or !(Test-Path -LiteralPath $kiwix)) {
    throw 'Missing library programs. Download the Shared-Readers folder too.'
  }
  Unblock-File -LiteralPath $mini -ErrorAction SilentlyContinue
  # Relative paths keep the native command line short even in deeply nested packs.
  $zims = foreach ($dir in 'Core','Extras') {
    if (Test-Path -LiteralPath $dir) {
      Get-ChildItem -LiteralPath $dir -Recurse -File -Filter '*.zim' | ForEach-Object {
        '"' + $_.FullName.Substring($PSScriptRoot.TrimEnd('\').Length + 1) + '"'
      }
    }
  }
  if ($zims) {
    Get-ChildItem -LiteralPath (Split-Path $kiwix) -File | Unblock-File -ErrorAction SilentlyContinue
    $options = @("--address=$kiwixAddr", "--port=$libPort", '--nodatealiases', '--blockexternal') + @($zims)
    $servers += Start-Process -FilePath $kiwix -ArgumentList $options -NoNewWindow -PassThru
  } else {
    Write-Host 'No .zim archives found. Only PDFs and maps will be available.'
  }
  $options = @('--interfaces', $fileAddr, '--port', "$filePort", '--index', 'START-HERE.html', '--title', '"Estudely Ark"', '--quiet', '.')
  $servers += Start-Process -FilePath $mini -ArgumentList $options -NoNewWindow -PassThru
  $url = "http://127.0.0.1:$filePort/START-HERE.html?lib=$libPort&ai=$aiPort"
  $deadline = [DateTime]::UtcNow.AddSeconds(30)
  while ($true) {
    foreach ($server in $servers) {
      if ($server.HasExited) { throw "A library program stopped. Check ports $libPort and $filePort and the messages above." }
    }
    if ((Test-Ready $url) -and (!$zims -or (Test-Ready "http://127.0.0.1:$libPort/"))) { break }
    if ([DateTime]::UtcNow -ge $deadline) { throw "The library did not respond. Check ports $filePort and $libPort." }
    Start-Sleep -Milliseconds 250
  }
  if ($env:SHARE_LIBRARY) {
    $addresses = [Net.Dns]::GetHostAddresses([Net.Dns]::GetHostName()) | Where-Object {
      $_.AddressFamily -eq 'InterNetwork' -and ![Net.IPAddress]::IsLoopback($_)
    } | ForEach-Object { $_.IPAddressToString }
    $url += '&share=' + ($addresses -join ',')
    foreach ($ip in $addresses) { Write-Host "On the same Wi-Fi, open http://${ip}:$filePort/START-HERE.html?lib=$libPort" }
    Write-Host 'If Windows asks for network access, choose private networks.'
  }
  Write-Host "Open the library at $url"
  Write-Host 'Press Ctrl+C or close this window to stop the library.'
  if (!$env:NO_BROWSER) { Start-Process $url }
  while ($true) {
    foreach ($server in $servers) {
      if ($server.WaitForExit(500)) { throw 'A library program stopped. Check the messages above.' }
    }
  }
} finally {
  foreach ($server in $servers) {
    if (!$server.HasExited) { $server.Kill() }
  }
}
