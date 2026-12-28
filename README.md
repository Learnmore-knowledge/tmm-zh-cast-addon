# tinyMediaManager 中文角色名插件

一个用于 **tinyMediaManager v5** 的中文元数据增强插件，并把媒体库索引、演员角色查询和繁转简工具一起开源。

项目地址：

<https://github.com/Learnmore-knowledge/tmm-zh-cast-addon>

最新发布下载：

<https://github.com/Learnmore-knowledge/tmm-zh-cast-addon/releases/latest>

## 功能

- 把 TMDb 返回的演员角色名转换为中文
- 把演员、演职人员姓名和角色名转换为简体中文
- 电影/电视剧标题、剧情、标语、系列名，季名称、季简介，剧集标题与剧情自动翻译
- **平台中文优先**：TMDb 等平台已返回中文时直接采用中文，不再机器翻译；只有平台文本没有中文（或含日文假名）时才使用机器翻译兜底，最后统一繁转简
- 剧集列表、剧集元数据两条路径都支持翻译；可用 `translateEpisodeList` 控制剧集列表翻译
- 演员角色解析顺序：
  1. 内置映射和用户覆盖表
  2. 豆瓣演员表
  3. 中文维基作品页演员表
  4. 中文维基演员履历页
  5. 通用角色词表
  6. 仍未命中的英文角色，使用机器翻译兜底
- 演员维基履历缓存：同一个演员只抓取一次，后续作品复用
- 附带媒体库索引脚本：
  - 电影库只保留顶层数据源，递归识别所有子目录
  - 电视剧库自动生成分类、年份、月份级数据源，解决 tMM 只能识别数据源直接子目录的问题
- 附带 NFO 繁转简工具，用于处理已有 NFO
- 支持 Docker 版 tinyMediaManager
- 中文说明，开箱即用

## 适用环境

- tinyMediaManager 5.3.x
- 当前发布包使用 **tinyMediaManager 5.3.6** 构建和测试
- Windows 10/11
- Python 3.8+（索引器、NFO 工具）
- 运行插件本身需要 tinyMediaManager 自带的 Java 运行时
- 重新编译插件需要 JDK 中的 `javac`

如果你使用的 tinyMediaManager 版本不同，建议使用该版本的 `tmm.jar` 和 `lib/` 重新编译，见“从源码构建”。

## 安装插件

### 1. 下载

从 Releases 下载：

```text
zh-cast-addon-5.3.6.jar
```

或者直接使用仓库中的：

```text
addon/dist/zh-cast-addon-5.3.6.jar
```

### 2. 放到 tinyMediaManager 的 addons 目录

Windows 默认目录：

```text
%APPDATA%\tinyMediaManager\addons\
```

Docker 版映射到容器数据目录：

```text
/data/addons/
```

把 JAR 复制进去，文件名可以是：

```text
zh-cast-addon.jar
```

例如 Windows：

```powershell
Copy-Item .\zh-cast-addon-5.3.6.jar "$env:APPDATA\tinyMediaManager\addons\zh-cast-addon.jar"
```

### 3. 重启 tinyMediaManager

启动后在设置中配置通用刮削器。

## 配置通用刮削器

插件 ID 是：

```text
tmdb_zh
```

电影通用刮削器 `universal_movie` 和电视剧通用刮削器 `universal_tvshow` 中的字段需要指向 `tmdb_zh`。

最简单的方法是在关闭 tinyMediaManager 后运行：

```powershell
python tools\tmm-library-indexer\set_provider_all.py --apply
```

这个脚本会：

- 读取 tinyMediaManager 数据目录下的
  - `scraper_universal_movie.conf`
  - `scraper_universal_tvshow.conf`
- 把原来指向 `tmdb` 的字段改为 `tmdb_zh`
- 保留 `fallbackScrapers`、`imdb`、`-` 等非 TMDb 配置
- 自动备份原配置文件

也可以手动在 tinyMediaManager 界面中把所有元数据字段的刮削来源改为：

```text
TMDb 中文角色名
```

### 插件选项

可选的 provider 配置文件放在 tinyMediaManager 的 `data` 目录：

```text
scraper_tmdb_zh_movie.conf
scraper_tmdb_zh_tvshow.conf
```

内容示例：

```properties
onlineLookup=true
onlineActorLookup=true
doubanLookup=true
machineTranslate=true
translateEpisodeList=true
```

含义：

| 选项 | 默认 | 说明 |
|---|---|---|
| `onlineLookup` | `true` | 查询中文维基作品页 |
| `onlineActorLookup` | `true` | 查询中文维基演员履历页 |
| `doubanLookup` | `true` | 查询豆瓣演员表 |
| `machineTranslate` | `true` | 官方来源未命中时，用机器翻译生成中文角色名、姓名，以及无中文的标题/剧情/季简介/集简介 |
| `translateEpisodeList` | `true` | 刮削剧集列表时也翻译其中不含中文的剧集标题和剧情；关闭后仍会在逐集刮削时翻译 |

如果所在网络无法访问 Google，或不想使用机器翻译，可以设置为：

```properties
machineTranslate=false
```

官方来源仍然可以使用。

## 用户角色覆盖表

如果某些角色翻译不准确，可以手动覆盖：

```text
%APPDATA%\tinyMediaManager\addons\zh-cast-overrides.tsv
```

Docker 版：

```text
/data/addons/zh-cast-overrides.tsv
```

格式为 Tab 分隔：

```tsv
剧名或电影名	演员名	中文角色名
```

参考仓库中的：

```text
examples/zh-cast-overrides.example.tsv
```

## 元数据覆盖 / 图片覆盖

tinyMediaManager 的官方 addon API 只能注册刮削器（provider），不能修改核心的“不要覆盖现有数据”逻辑。核心代码中，元数据、图片、预告片共用同一个 `overwriteExistingItems` 开关，所以只在插件里加两个复选框无法真正拦住核心写图片。

本仓库附带独立的覆盖策略工具：

```text
tools/tmm-overwrite-policy/
```

它是本地策略工具，不是 tMM 刮削器 addon；在关闭 tMM 后修改 `movies.json` / `tvShows.json`：

- **允许覆盖元数据 + 禁止图片**（推荐）
  - `doNotOverwriteExistingData=false`
  - 从 `scraperMetadataConfig`、`tvShowScraperMetadataConfig`、`episodeScraperMetadataConfig` 中移除所有图片字段
  - `writeActorImages=false`
  - `extractArtworkFromVsmeta=false`
- **禁止元数据 + 禁止图片**
  - `doNotOverwriteExistingData=true`
- **只覆盖图片**
  - 只保留图片字段，`writeActorImages=true`
- **同时覆盖元数据和图片**
  - `doNotOverwriteExistingData=false`，并且保留图片字段

Windows 双击：

```text
tools\tmm-overwrite-policy\Start.cmd
```

勾选“允许覆盖已有元数据”和“允许覆盖已有图片”后应用。工具会阻止 tMM 正在运行时修改配置，并自动备份原 JSON。

命令行等价方式：

```powershell
python tools\tmm-overwrite-policy\apply_overwrite_policy.py 1 0
```

两个参数依次是：元数据覆盖 `1/0`、图片覆盖 `1/0`。

这工具只改配置；要保护已有的手工选图，刮削时还必须确保“刮削下列项目”里没有勾选任何图片字段。只勾选“允许覆盖元数据”后，tMM 会重新写入平台中文元数据，但不会触碰海报、背景图、季图、集缩略图和演员图。

## 使用插件刮削

在 tinyMediaManager 中选择电影或电视剧，点击“刮削”。

重点：

1. 确认元数据刮削器是 `universal_movie` 或 `universal_tvshow`
2. 选择简体中文语言
3. 在“刮削下列项目”中至少勾选：
   - `TITLE`
   - `ORIGINAL_TITLE`
   - `PLOT`
   - `TAGLINE`
   - `ACTORS`
   - 电视剧额外勾选 `SEASON_NAMES`、`SEASON_OVERVIEW`
4. **取消勾选“不要覆盖现有数据”**
5. 不需要勾选“强制以空值覆盖”

如果“不要覆盖现有数据”保持勾选，已有的英文角色和繁体剧情会保留下来，新抓取的中文值不会覆盖它们。

电视剧对话框里还有一个“剧集”字段组。为了先处理电视剧主演员表：

- 清空“剧集”字段列表
- 只保留“电视剧”字段列表

这样不会对全部 25,000 多集进行逐集重抓。

如果需要翻译现有剧集的集标题、集简介、分集演员/演职人员，在剧集列表右键选择：

```text
刮削集元数据
```

并保持“不要覆盖现有数据”不勾选。插件会在逐集刮削时翻译平台没有中文的标题和简介；如果 TMDb 之后补了中文，下一次覆盖刮削会直接使用平台中文。

`translateEpisodeList=true` 时，刮削电视剧主元数据也会顺带翻译剧集列表；大库可以先在 provider 配置里设为 `false`，只在需要时逐集刮削。

## 媒体库索引

### 为什么电视剧需要索引

tinyMediaManager 5.3.5+ 支持嵌套数据源，但父数据源会跳过已经作为独立数据源的子目录。

媒体扫描器行为：

- **电影**：会递归扫描数据源下的所有子目录
- **电视剧**：只把数据源的直接子目录当作剧集目录

因此类似下面这种电视剧结构：

```text
动漫
└─ 2010 新番
   └─ 2010 01月新番
      └─ 无头骑士异闻录
         └─ Season 0
```

如果直接添加 `动漫` 作为电视剧数据源，tMM 可能只会把 `2010 新番` 当作一个电视剧目录。

### 索引器用法

脚本：

```text
tools/tmm-library-indexer/index_tmm.py
```

示例：

```powershell
python tools\tmm-library-indexer\index_tmm.py `
  --tv-root "\\NAS\Media\动漫" `
  --tv-root "\\NAS\Media\电视剧" `
  --movie-root "\\NAS\Media\电影" `
  --movie-root "\\NAS\Media\动画电影"
```

默认是试运行，只打印将要写入的数据源，不修改配置。

确认后执行：

```powershell
python tools\tmm-library-indexer\index_tmm.py `
  --tv-root "\\NAS\Media\动漫" `
  --tv-root "\\NAS\Media\电视剧" `
  --movie-root "\\NAS\Media\电影" `
  --movie-root "\\NAS\Media\动画电影" `
  --apply
```

应用索引前需要关闭 tinyMediaManager。

### 电影数据源

电影库只需要添加顶层目录：

```text
动画电影
```

它下面的：

```text
动画电影 国语
动画电影 日语
动画电影 英语
```

不要再次单独添加为数据源。否则父数据源会跳过它们。

### 电视剧数据源

索引器会扫描并生成：

- `动漫 国语 / 日语 / 英语`
- `动漫 连载` 下每个月目录
- `电视剧\国产剧集 / 日韩剧集 / 欧美剧集 / 港台剧集`

脚本会递归识别包含 `Season x`、`Specials`、`tvshow.nfo` 或分集视频的目录，并把它们的父目录作为数据源。

### 启动前自动刷新索引

可以使用：

```text
tools/tmm-library-indexer/Start-TmmIndexed.ps1
```

示例：

```powershell
powershell -ExecutionPolicy Bypass -File .\tools\tmm-library-indexer\Start-TmmIndexed.ps1 `
  -TmmHome "C:\tinyMediaManagerV5" `
  -TvRoot "\\NAS\Media\动漫","\\NAS\Media\电视剧" `
  -MovieRoot "\\NAS\Media\电影","\\NAS\Media\动画电影"
```

它会先更新数据源索引，再启动 tinyMediaManager。

## 批量刮削脚本

脚本：

```text
tools/tmm-library-indexer/run_full_zh_scrape.ps1
```

示例：

```powershell
powershell -ExecutionPolicy Bypass -File .\tools\tmm-library-indexer\run_full_zh_scrape.ps1 `
  -TmmHome "C:\tinyMediaManagerV5"
```

执行过程：

1. 复制最新插件 JAR 到 addons
2. 临时设置刮削字段和覆盖选项
3. 依次刮削电影、电视剧
4. 结束后恢复原有设置
5. 保留 `nfoWriteAllActors=false`

这个脚本会运行很长时间，期间需要保持 tinyMediaManager 界面关闭。

## 已有 NFO 演职人员姓名翻译

插件只在下一次刮削时翻译姓名和剧组职位；更新插件不会自动回写旧 NFO。  
如果旧电影 NFO 里还有 `Tim Faraday`、`Naomi Joy Todd`、`Executive Producer`、`Camera` 这类英文，可以用：

```text
tools/tmm-nfo-person-translator/translate_movie_nfo_people.py
```

它会只改电影 NFO 里的：

- `actor/name`、`actor/role`
- `producer/name`、`producer/role`
- `crew/name`、`crew/role` 的 `subrole` 属性
- `director`、`credits`、`writer` 姓名

不会改图片、评分、剧情和其他电影字段。已含中文的姓名/角色会保留；英文职务优先用内置对照表翻译，其他英文姓名用 Google 机器翻译兜底，翻译结果仍不含中文时保留原文。

试运行：

```powershell
python tools\tmm-nfo-person-translator\translate_movie_nfo_people.py --dry-run `
  "\\NAS\Media\影视资源\电影" `
  "\\NAS\Media\影视资源\动画电影"
```

执行并备份：

```powershell
python tools\tmm-nfo-person-translator\translate_movie_nfo_people.py `
  --backup-dir "D:\tmm-nfo-backup" `
  "\\NAS\Media\影视资源\电影" `
  "\\NAS\Media\影视资源\动画电影"
```

执行后需要让 Emby/tMM 重新读取 NFO 或刷新元数据。以后新的刮削会直接由插件翻译；TMDb 补了官方中文后，下一次覆盖刮削会采用官方中文。

## 繁转简工具

脚本：

```text
tools/tmm-nfo-simplifier/convert_nfos.py
```

用于处理已有 NFO 中的繁体文本。

试运行：

```powershell
python tools\tmm-nfo-simplifier\convert_nfos.py --root "\\NAS\Media\影视资源"
```

确认后执行：

```powershell
python tools\tmm-nfo-simplifier\convert_nfos.py --root "\\NAS\Media\影视资源" --apply
```

特点：

- 只转换指定的文本标签，例如 `title`、`plot`、`role`、`name`、`tagline`
- 包含日文假名的文本保持不变
- 默认只试运行
- 默认使用插件资源目录中的 OpenCC 字典
- 可以用 `--dict-dir` 指定字典目录

插件在刮削阶段已经会对电影、电视剧主信息进行繁转简；这个工具主要用于补处理已有 NFO 和分集 NFO。

## 从源码构建

依赖：

- Python 3.8+
- JDK，提供 `javac`
- tinyMediaManager 安装目录，里面包含 `tmm.jar` 和 `lib/`

构建：

```powershell
python addon\build_addon.py `
  --tmm-home "C:\tinyMediaManagerV5" `
  --java-home "C:\Program Files\Java\jdk-21" `
  --out addon\dist\zh-cast-addon.jar
```

默认输出：

```text
addon/dist/zh-cast-addon.jar
```

当前仓库发布的预编译包使用 tinyMediaManager 5.3.6 的 API 构建。升级 tMM 后，如果出现 API 变化，请使用新版本的 `tmm.jar` 重新构建。

## 常见问题

### 设置后角色仍然是英文

检查：

- `universal_movie` / `universal_tvshow` 的演员字段是否指向 `tmdb_zh`
- 刮削对话框里是否取消了“不要覆盖现有数据”
- 插件是否成功加载，日志中是否有：

```text
ZhCastTvShowProvider initialized
```

- 如果不想使用机器翻译，是否有足够的中文维基、豆瓣数据
- 如果网络有代理，tinyMediaManager 的代理设置是否配置正确

### 中文角色名出现机翻结果

这是设计行为：官方来源优先，官方来源没有命中时才使用机器翻译。

可以通过 `zh-cast-overrides.tsv` 修正个别角色名。

### 单字符剧集目录名导致识别成 Season 1

tinyMediaManager 的电视剧扫描器会把长度为 1 的目录当作额外一层分类目录处理。

例如：

```text
国产剧集/宫/Season 1
```

`宫` 只有一个字符，tMM 会把它当作分类目录，然后把下面的 `Season 1` 当成剧集，最终显示为 `Season 1`。

处理方式是把剧集目录改成至少两个字符，例如：

```text
国产剧集/宫 (2011)/Season 1
```

`tvshow.nfo` 里的标题仍然可以是 `宫`，tMM 会优先读取 NFO 中的标题，显示名仍是 `宫`。

### 电视剧识别不全

运行：

```powershell
python tools\tmm-library-indexer\index_tmm.py --tv-root "\\NAS\Media\动漫" --tv-root "\\NAS\Media\电视剧" --movie-root "\\NAS\Media\电影" --apply
```

并确认：

- 执行前关闭 tMM
- 电视剧数据源位于正确的月份、分类层级
- 不要把 `动漫`、`动漫 连载` 和月份目录同时作为互相嵌套的数据源

### Docker 版

把 JAR 放进映射到 `/data` 的目录：

```text
<宿主机数据目录>/addons/zh-cast-addon.jar
```

然后重启容器。

## 项目结构

```text
addon/
  src/main/java/yg/tmm/addon/zhcast/    Java 插件源码
  src/main/resources/                   内置映射、OpenCC 字典、SPI 服务文件
  dist/zh-cast-addon-5.3.6.jar          预编译插件
  build_addon.py                        构建脚本
tools/
  tmm-library-indexer/                  数据源索引和批处理工具
  tmm-nfo-simplifier/                   NFO 繁转简工具
examples/
  zh-cast-overrides.example.tsv         用户覆盖表示例
```

## 致谢与免责声明

- 角色数据来自 TMDb、豆瓣、中文维基百科等公开来源
- 机器翻译使用公开网络翻译接口
- 项目与 tinyMediaManager、TMDb、豆瓣、维基媒体、Google 没有官方关联
- 公开来源可能出现缺失、延迟或翻译差异，欢迎通过 override 文件补充

## 许可证

MIT License，详见 [LICENSE](LICENSE)。

OpenCC 字典来自 OpenCC 项目，遵循 Apache License 2.0，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
