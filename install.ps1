# Mobile AI Coder: installs or updates the computer version on Windows, for your user only (no administrator needed).
& {
  $ErrorActionPreference = 'Stop'; $ProgressPreference = 'SilentlyContinue'
  $base = if ($env:MAC_BASE) { $env:MAC_BASE } else { 'https://github.com/Sjefke123/mobile-ai-coder-ultimate/raw/main/releases/desktop' }
  $file = 'mobile-ai-coder-win-x64.zip'
  $tmp = Join-Path ([IO.Path]::GetTempPath()) ('mac-' + [guid]::NewGuid()); New-Item -ItemType Directory $tmp | Out-Null
  try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
    Write-Host '1/3  Downloading Mobile AI Coder (43 MB)...'
    $zip = Join-Path $tmp $file; $sums = Join-Path $tmp 'sums.txt'
    Invoke-WebRequest "$base/$file" -OutFile $zip -UseBasicParsing
    Invoke-WebRequest "$base/SHA256SUMS.txt" -OutFile $sums -UseBasicParsing
    $line = Get-Content $sums | Where-Object { $_ -match "\s$([regex]::Escape($file))$" } | Select-Object -First 1
    if (-not $line -or (Get-FileHash $zip -Algorithm SHA256).Hash -ne ($line -split '\s+')[0]) { throw 'The download is not complete or was just updated. Wait 5 minutes and try again.' }

    Write-Host '2/3  Installing...'
    $run = Join-Path $HOME '.mobileaicoder/running.url'
    if (Test-Path $run) {   # close the old version first
      $u = (Get-Content $run -Raw).Trim(); $i = $u.IndexOf('/?t=')
      try {   # a session cookie works in old and new PowerShell
        $web = New-Object Microsoft.PowerShell.Commands.WebRequestSession
        $web.Cookies.Add([Uri]$u.Substring(0, $i), (New-Object Net.Cookie 'mac', $u.Substring($i + 4)))
        Invoke-WebRequest ($u.Substring(0, $i) + '/api/quit') -Method Post -Body '{}' -ContentType 'application/json' -WebSession $web -UseBasicParsing -TimeoutSec 3 | Out-Null } catch { }
      Start-Sleep 2
    }
    Expand-Archive $zip (Join-Path $tmp 'new')
    $dir = Join-Path $env:LOCALAPPDATA 'MobileAICoderApp'
    # a stuck old copy would keep its files locked: stop only programs that run from this app's own folder
    Get-Process java, javaw -ErrorAction SilentlyContinue | Where-Object { $_.Path -and $_.Path.StartsWith($dir + '\', [StringComparison]::OrdinalIgnoreCase) } | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep 1
    if (Test-Path $dir) { Remove-Item $dir -Recurse -Force }
    Move-Item (Join-Path $tmp 'new/MobileAICoder') $dir
    $java = Join-Path $dir 'runtime\bin\javaw.exe'; $arg = '-jar "' + (Join-Path $dir 'app.jar') + '"'
    if (-not $env:MAC_NO_START) {
      $sh = New-Object -ComObject WScript.Shell
      foreach ($place in 'Desktop', 'Programs') {
        $l = $sh.CreateShortcut((Join-Path ([Environment]::GetFolderPath($place)) 'Mobile AI Coder.lnk'))
        $l.TargetPath = $java; $l.Arguments = $arg; $l.WorkingDirectory = $dir; $l.IconLocation = (Join-Path $dir 'icon.ico'); $l.Save()
      }
      foreach ($place in 'Desktop', 'Programs') {   # update from outside, also when the app will not open
        $l = $sh.CreateShortcut((Join-Path ([Environment]::GetFolderPath($place)) 'Update Mobile AI Coder.lnk'))
        $l.TargetPath = 'powershell.exe'; $l.IconLocation = (Join-Path $dir 'icon.ico')
        $l.Arguments = '-NoProfile -ExecutionPolicy Bypass -Command "irm https://raw.githubusercontent.com/Sjefke123/mobile-ai-coder-ultimate/main/install.ps1 | iex; Read-Host ''Press Enter to close''"'
        $l.Save()
      }
      Start-Process $java $arg -WorkingDirectory $dir
    }
    Write-Host "3/3  Done! 'Mobile AI Coder' is on your desktop and in the Start menu."
  } catch { Write-Host "Not installed: $($_.Exception.Message)" -ForegroundColor Red }
  finally { Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue }
}
