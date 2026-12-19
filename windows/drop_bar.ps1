# one-todo edge drop strip (WPF, always-on-top)
# Usage: powershell -STA -NoProfile -ExecutionPolicy Bypass -File drop_bar.ps1
Add-Type -AssemblyName PresentationFramework
Add-Type -AssemblyName PresentationCore
Add-Type -AssemblyName WindowsBase
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$URL = 'https://eink-notes.app.workbuddy.host/.cloud/database/rest/notes'
$KEY = 'wbpk_JTSiVwViLeQIy7z7Ctz5W9_bkMsOIQi6ZO5joWhXpWJOz0mvE51e4p8'
$script:mainBat = Join-Path $PSScriptRoot '发到one-todo.bat'

# ---------- UI ----------
$win = New-Object System.Windows.Window
$win.Title = 'one-todo 投放条'
$win.WindowStyle = 'None'
$win.AllowsTransparency = $true
$win.Topmost = $true
$win.ShowInTaskbar = $false
$win.ShowActivated = $false
$win.Background = [System.Windows.Media.Brushes]::Transparent
$win.ResizeMode = 'NoResize'

$wa = [System.Windows.SystemParameters]::WorkArea
$script:W_NARROW = 74.0
$script:W_WIDE   = 240.0

function Set-Width([double]$w) {
    $win.Width = $w
    $win.Left = $wa.Right - $w - 2
}

$border = New-Object System.Windows.Controls.Border
$border.CornerRadius = '14,0,0,14'
$border.BorderThickness = '1,1,0,1'
$border.BorderBrush = [System.Windows.Media.Brushes]::Gray
$script:bgIdle  = New-Object System.Windows.Media.SolidColorBrush ([System.Windows.Media.Color]::FromArgb(210,31,41,55))
$border.Background = $script:bgIdle
$border.Padding = '10,14,10,14'

$txt = New-Object System.Windows.Controls.TextBlock
$txt.Text = "拖选中文本到此`n发到 one-todo"
$txt.Foreground = [System.Windows.Media.Brushes]::White
$txt.FontSize = 12.5
$txt.TextAlignment = 'Center'
$txt.LineHeight = 19
$txt.VerticalAlignment = 'Center'
$txt.HorizontalAlignment = 'Center'
$txt.TextWrapping = 'Wrap'
$border.Child = $txt
$win.Content = $border

$win.Height = 250
$win.Top = $wa.Bottom - 250 - 8
Set-Width $script:W_NARROW

# ---------- send ----------
function Send-Todo([string]$text, [string]$dev) {
    $body = @{ text = $text; device = $dev } | ConvertTo-Json -Compress
    Invoke-RestMethod -Uri $URL -Method Post `
        -Headers @{ 'x-wb-webapp-access-key' = $KEY } `
        -ContentType 'application/json; charset=utf-8' `
        -Body ([System.Text.Encoding]::UTF8.GetBytes($body)) | Out-Null
}

function Flash([string]$msg, [System.Windows.Media.SolidColorBrush]$bg) {
    $txt.Text = $msg
    $border.Background = $bg
    $timer = New-Object System.Windows.Threading.DispatcherTimer
    $timer.Interval = [TimeSpan]::FromSeconds(1.3)
    $timer.add_Tick({
        $txt.Text = "拖选中文本到此`n发到 one-todo"
        $border.Background = $script:bgIdle
        Set-Width $script:W_NARROW
        $this.Stop()
    })
    $timer.Start()
}

function Get-DragText($data) {
    if ($data -eq $null) { return $null }
    try {
        if ($data.GetDataPresent([System.Windows.DataFormats]::UnicodeText)) {
            return [string]$data.GetData([System.Windows.DataFormats]::UnicodeText)
        }
        if ($data.GetDataPresent([System.Windows.DataFormats]::FileDrop)) {
            $files = $data.GetData([System.Windows.DataFormats]::FileDrop)
            if ($files.Count -gt 0) {
                $p = $files[0]
                if ((Get-Item $p).Length -lt 1MB) { return [System.IO.File]::ReadAllText($p) }
                return "(文件过大: $p)"
            }
        }
    } catch { return $null }
    return $null
}

# ---------- drag events ----------
$border.Add_DragEnter({
    param($s, $e)
    if ((Get-DragText $e.Data) -ne $null) {
        $txt.Text = "松手 ✓`n发送到 one-todo"
        $border.Background = New-Object System.Windows.Media.SolidColorBrush ([System.Windows.Media.Color]::FromArgb(230,10,125,60))
        Set-Width $script:W_WIDE
        $e.Effects = 'Copy'
        $e.Handled = $true
    } else {
        $e.Effects = 'None'
        $e.Handled = $true
    }
})
$border.Add_DragOver({
    param($s, $e)
    if ((Get-DragText $e.Data) -ne $null) { $e.Effects = 'Copy' } else { $e.Effects = 'None' }
    $e.Handled = $true
})
$border.Add_DragLeave({
    param($s, $e)
    $txt.Text = "拖选中文本到此`n发到 one-todo"
    $border.Background = $script:bgIdle
    Set-Width $script:W_NARROW
})
$border.Add_Drop({
    param($s, $e)
    $e.Handled = $true
    $t = Get-DragText $e.Data
    if ($t -eq $null -or $t.Trim().Length -eq 0) { return }
    $t = $t.Trim()
    if ($t.Length -gt 2000) { $t = $t.Substring(0,2000) + '…' }
    $ok = New-Object System.Windows.Media.SolidColorBrush ([System.Windows.Media.Color]::FromArgb(235,10,125,60))
    $err = New-Object System.Windows.Media.SolidColorBrush ([System.Windows.Media.Color]::FromArgb(235,179,38,30))
    try {
        Send-Todo $t 'pc-drop' | Out-Null
        Flash "已发送 ✓`n去墨水屏看看" $ok
    } catch {
        Flash "发送失败 ✗`n$($_.Exception.Message)" $err
    }
})

# mouse: double-click opens main window, right-click menu
$border.Add_MouseLeftButtonUp({
    param($s, $e)
    if ($e.ClickCount -ge 2) { if (Test-Path $script:mainBat) { Start-Process $script:mainBat } }
})

$menu = New-Object System.Windows.Controls.ContextMenu
$miOpen = New-Object System.Windows.Controls.MenuItem
$miOpen.Header = '打开 one-todo 主窗口'
$miOpen.add_Click({ if (Test-Path $script:mainBat) { Start-Process $script:mainBat } })
$miExit = New-Object System.Windows.Controls.MenuItem
$miExit.Header = '退出投放条'
$miExit.add_Click({ $win.Close() })
[void]$menu.Items.Add($miOpen)
[void]$menu.Items.Add($miExit)
$border.ContextMenu = $menu

# keep right position on dpi/screen change
$win.Add_Closed({ $script:closed = $true })

$app = New-Object System.Windows.Application
[void]$app.Run($win)
