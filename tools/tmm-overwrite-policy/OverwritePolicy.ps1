Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()

$data = Join-Path $env:APPDATA 'tinyMediaManager\data'
$py = Join-Path $PSScriptRoot 'apply_overwrite_policy.py'
$tmm = Get-Process -Name tinyMediaManager,tinyMediaManagerCMD -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -or $_.CPU -gt 0 }
if ($tmm) {
    [System.Windows.Forms.MessageBox]::Show('请先退出 tinyMediaManager，再运行本工具。' + [Environment]::NewLine + '设置会在退出后自动保存；退出 tMM 后重新运行本工具。', 'tMM 覆盖策略', 'OK', 'Information') | Out-Null
    exit
}

$metadataOverwrite = $false
$imageOverwrite = $false
try {
    $mv = Get-Content -LiteralPath (Join-Path $data 'movies.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    $metadataOverwrite = -not [bool]$mv.doNotOverwriteExistingData
    $art = @('POSTER','FANART','BANNER','CLEARLOGO','CLEARART','THUMB','DISCART','KEYART','SQUAREART','EXTRAFANART','CHARACTERART')
    $imageOverwrite = @($mv.scraperMetadataConfig | Where-Object { $art -contains $_ }).Count -gt 0
} catch { }

$form = New-Object System.Windows.Forms.Form
$form.Text = 'tinyMediaManager 覆盖策略'
$form.Width = 620
$form.Height = 300
$form.StartPosition = 'CenterScreen'
$form.FormBorderStyle = 'FixedDialog'
$form.MaximizeBox = $false

$title = New-Object System.Windows.Forms.Label
$title.Text = '选择重新刮削时允许覆盖的内容'
$title.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 12, [System.Drawing.FontStyle]::Bold)
$title.AutoSize = $true
$title.Location = New-Object System.Drawing.Point(25, 20)
$form.Controls.Add($title)

$note = New-Object System.Windows.Forms.Label
$note.Text = "元数据：标题、剧情、评分、演员表等`r`n图片：海报、背景图、Logo、演员图等`r`n`r`n关闭图片覆盖后，图片字段会从自动刮削中移除。"
$note.AutoSize = $true
$note.ForeColor = [System.Drawing.Color]::DimGray
$note.Location = New-Object System.Drawing.Point(28, 62)
$form.Controls.Add($note)

$cbMeta = New-Object System.Windows.Forms.CheckBox
$cbMeta.Text = '允许覆盖已有元数据'
$cbMeta.AutoSize = $true
$cbMeta.Location = New-Object System.Drawing.Point(30, 145)
$cbMeta.Checked = $metadataOverwrite
$form.Controls.Add($cbMeta)

$cbImage = New-Object System.Windows.Forms.CheckBox
$cbImage.Text = '允许覆盖已有图片'
$cbImage.AutoSize = $true
$cbImage.Location = New-Object System.Drawing.Point(30, 180)
$cbImage.Checked = $imageOverwrite
$form.Controls.Add($cbImage)

$btnApply = New-Object System.Windows.Forms.Button
$btnApply.Text = '应用'
$btnApply.Width = 100
$btnApply.Location = New-Object System.Drawing.Point(365, 220)
$form.Controls.Add($btnApply)

$btnClose = New-Object System.Windows.Forms.Button
$btnClose.Text = '关闭'
$btnClose.Width = 100
$btnClose.Location = New-Object System.Drawing.Point(475, 220)
$form.Controls.Add($btnClose)

$btnApply.Add_Click({
    $m = if ($cbMeta.Checked) { '1' } else { '0' }
    $i = if ($cbImage.Checked) { '1' } else { '0' }
    $output = & python -X utf8 $py $m $i 2>&1
    [System.Windows.Forms.MessageBox]::Show(($output -join [Environment]::NewLine), 'tMM 覆盖策略', 'OK', 'Information') | Out-Null
    $form.Close()
})
$btnClose.Add_Click({ $form.Close() })

[System.Windows.Forms.Application]::Run($form)
