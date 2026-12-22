# Mobile AI Coder: installs, updates, repairs or rolls back the computer version on Windows, for your user only (no administrator needed).
# Works on its own, also when the app does not open. $env:MAC_MODE = update (default), repair or rollback.
& {
  $ErrorActionPreference = 'Stop'; $ProgressPreference = 'SilentlyContinue'
  $mode = if ($env:MAC_MODE) { $env:MAC_MODE } else { 'update' }
  $repo = 'https://github.com/Sjefke123/mobile-ai-coder-ultimate'
  $file = 'mobile-ai-coder-win-x64.zip'
  $data = Join-Path $HOME '.mobileaicoder'; $cache = Join-Path $data 'download'; New-Item -ItemType Directory -Force $cache | Out-Null
  $dir = Join-Path $env:LOCALAPPDATA 'MobileAICoderApp'; $prev = "$dir.previous"
  $tmp = Join-Path ([IO.Path]::GetTempPath()) ('mac-' + [guid]::NewGuid()); New-Item -ItemType Directory $tmp | Out-Null

  function VersionOf($d) { $f = Join-Path $d 'VERSION'; if (Test-Path $f) { (Get-Content $f -Raw).Trim() } else { '' } }
  function Write-UpdateLog($t) { Add-Content (Join-Path $data 'update-history.log') ((Get-Date -Format 'yyyy-MM-dd HH:mm') + "  $t") }
  function Healthy($d) {
    $p = Start-Process (Join-Path $d 'runtime\bin\java.exe') ('-jar "' + (Join-Path $d 'app.jar') + '" --self-test') -PassThru -WindowStyle Hidden
    $null = $p.Handle
    if (-not $p.WaitForExit(60000)) { $p.Kill(); return $false }
    return $p.ExitCode -eq 0
  }
  function QuitApp {
    $run = Join-Path $data 'running.url'
    if (Test-Path $run) {
      $u = (Get-Content $run -Raw).Trim(); $i = $u.IndexOf('/?t=')
      try {   # a session cookie works in old and new PowerShell
        $web = New-Object Microsoft.PowerShell.Commands.WebRequestSession
        $web.Cookies.Add([Uri]$u.Substring(0, $i), (New-Object Net.Cookie 'mac', $u.Substring($i + 4)))
        Invoke-WebRequest ($u.Substring(0, $i) + '/api/quit') -Method Post -Body '{}' -ContentType 'application/json' -WebSession $web -UseBasicParsing -TimeoutSec 3 | Out-Null } catch { }
      Start-Sleep 2
    }
    # a stuck copy would keep its files locked: stop only programs that run from this app's own folder
    Get-Process java, javaw -ErrorAction SilentlyContinue | Where-Object { $_.Path -and $_.Path.StartsWith($dir + '\', [StringComparison]::OrdinalIgnoreCase) } | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep 1
  }
  function Finish {
    $java = Join-Path $dir 'runtime\bin\javaw.exe'; $arg = '-jar "' + (Join-Path $dir 'app.jar') + '"'
    if ($env:MAC_NO_START) { return }
    $sh = New-Object -ComObject WScript.Shell
    foreach ($place in 'Desktop', 'Programs') {
      $l = $sh.CreateShortcut((Join-Path ([Environment]::GetFolderPath($place)) 'Mobile AI Coder.lnk'))
      $l.TargetPath = $java; $l.Arguments = $arg; $l.WorkingDirectory = $dir; $l.IconLocation = (Join-Path $dir 'icon.ico'); $l.Save()
      $l = $sh.CreateShortcut((Join-Path ([Environment]::GetFolderPath($place)) 'Update Mobile AI Coder.lnk'))   # works when the app will not open
      $l.TargetPath = 'powershell.exe'; $l.IconLocation = (Join-Path $dir 'icon.ico')
      $l.Arguments = '-NoProfile -ExecutionPolicy Bypass -Command "irm https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/main/install.ps1 | iex; Read-Host ''Press Enter to close''"'
      $l.Save()
    }
    Start-Process $java $arg -WorkingDirectory $dir
  }

  try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
    $old = VersionOf $dir
    if ($mode -eq 'rollback') {
      if (-not (Test-Path $prev)) { throw 'There is no previous version to go back to.' }
      QuitApp
      $swap = "$dir.swap"; if (Test-Path $swap) { Remove-Item $swap -Recurse -Force }
      if (Test-Path $dir) { Move-Item $dir $swap }
      Move-Item $prev $dir; if (Test-Path $swap) { Move-Item $swap $prev }
      Set-Content (Join-Path $data 'previous-version') (VersionOf $prev)
      Write-UpdateLog "rollback $old -> $(VersionOf $dir)  ok"
      Finish; Write-Host 'Done! You are back on the previous version.'; return
    }

    Write-Host '1/3  Downloading Mobile AI Coder...'
    if ($env:MAC_BASE) { $base = $env:MAC_BASE } else {   # the GitHub Release, or the copy in the repository while that release is not there yet
      $v = (Invoke-RestMethod "$repo/raw/main/releases/desktop.json").version
      $base = "$repo/releases/download/desktop-v$v"
      try { Invoke-WebRequest "$base/$file" -Method Head -UseBasicParsing | Out-Null; Invoke-WebRequest "$base/SHA256SUMS.txt" -Method Head -UseBasicParsing | Out-Null } catch { $base = "$repo/raw/main/releases/desktop" }
    }
    $sums = Join-Path $tmp 'sums.txt'
    if ($base.StartsWith('file:')) { Copy-Item (Join-Path ([Uri]$base).LocalPath 'SHA256SUMS.txt') $sums } else { Invoke-WebRequest "$base/SHA256SUMS.txt" -OutFile $sums -UseBasicParsing }
    $line = Get-Content $sums | Where-Object { $_ -match "\s$([regex]::Escape($file))$" } | Select-Object -First 1
    if (-not $line) { throw 'The list of checksums is not complete. Wait 5 minutes and try again.' }
    $want = ($line -split '\s+')[0]
    $zip = Join-Path $cache ($want.Substring(0, 12) + "-$file")
    if (-not ((Test-Path $zip) -and (Get-FileHash $zip -Algorithm SHA256).Hash -eq $want)) {
      if ($base.StartsWith('file:')) { Copy-Item (Join-Path ([Uri]$base).LocalPath $file) $zip }
      elseif (Get-Command curl.exe -ErrorAction SilentlyContinue) {   # goes on where a stopped download was
        & curl.exe -fL --retry 3 -C - --progress-bar -o $zip "$base/$file"
        if ($LASTEXITCODE -ne 0) { & curl.exe -fL --retry 3 --progress-bar -o $zip "$base/$file" }
        if ($LASTEXITCODE -ne 0) { throw 'The download stopped. Run this again: it goes on where it was.' }
      } else { Invoke-WebRequest "$base/$file" -OutFile $zip -UseBasicParsing }
    }
    if ((Get-FileHash $zip -Algorithm SHA256).Hash -ne $want) { Remove-Item $zip -Force; throw 'The download is damaged or was just updated. Wait 5 minutes and try again.' }

    Write-Host '2/3  Installing...'
    Expand-Archive $zip (Join-Path $tmp 'new')
    $new = Join-Path $tmp 'new\MobileAICoder'
    if (-not (Healthy $new)) { throw 'The new version does not start on this computer. Nothing was changed.' }
    QuitApp
    if (Test-Path $prev) { Remove-Item $prev -Recurse -Force }
    if (Test-Path $dir) { Move-Item $dir $prev }
    try { Move-Item $new $dir; if (-not (Healthy $dir)) { throw 'it does not start' } }
    catch {
      if (Test-Path $dir) { Remove-Item $dir -Recurse -Force }
      if (Test-Path $prev) { Move-Item $prev $dir }
      throw "Installing did not work, so the old version was put back ($($_.Exception.Message))."
    }
    if (Test-Path $prev) { Set-Content (Join-Path $data 'previous-version') $(if ($old) { $old } else { 'older' }) }
    Remove-Item (Join-Path $cache '*') -Force -ErrorAction SilentlyContinue
    Write-UpdateLog "$mode $(if ($old) { $old } else { 'new' }) -> $(VersionOf $dir)  ok"
    Finish
    Write-Host "3/3  Done! 'Mobile AI Coder' is on your desktop and in the Start menu."
  } catch { Write-UpdateLog "failed: $($_.Exception.Message)"; Write-Host "Not installed: $($_.Exception.Message)" -ForegroundColor Red; if ($env:MAC_STRICT) { exit 1 } }
  finally { Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue }
}
