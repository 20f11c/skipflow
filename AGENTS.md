# AGENTS.md — SkipFlow 维护 / CI / 发布速查

> 给自动化编码代理看的工作约定。改代码、改规则、发版、查构建前先读本文件。
> 环境里 `gh` 已安装并登录：查 CI、Release、日志优先用 `gh`，不要靠猜，也不要反复打匿名 GitHub API（会 429）。

## 0. 项目根目录

- 仓库根：`/root/workspace/skipflow`
- 分支：`main` 是对外正式线，`dev` 是日常调试线。
- 远程：`origin = git@github.com:20f11c/skipflow.git`
- Android 构建统一在 GitHub Actions 上跑，CI 用 JDK 17 + Gradle 9.9.4（仓库没有 `gradlew`，本机也不一定有 Gradle）。

## 1. 三条发布线的入口

| 产物 | 触发 | Workflow | 去向 |
|---|---|---|---|
| 主 App 调试版 | push `dev`，或手动 `workflow_dispatch` | `.github/workflows/android.yml` | 滚动 prerelease tag `debug`，资产 `app-debug.apk` |
| 主 App 正式版 | push `main` 且触发构建 | `.github/workflows/android.yml` | 新 tag `v<RELEASE_VERSION_NAME>+<RELEASE_VERSION_CODE>`，资产 `app-release.apk` |
| 官方规则包 | push `main`（规则/版本引用相关路径） | `.github/workflows/rules-publish.yml` | 重签 `.sig` 并回写 `main`；客户端从 `@main` 拉取 |
| 采集器 APK | 只能手动 `workflow_dispatch` | `.github/workflows/capture-compile.yml` | 写入同一个 `debug` release，资产 `capture-debug.apk` |
| 官网静态页 | push `main` 且 `site/**` 变化 | `.github/workflows/pages.yml` | GitHub Pages |
| 规则版本引用校验 | push/PR 改规则、README、site 等 | `.github/workflows/rule-version-check.yml` | 只校验，不发布 |

## 2. 版本号与分支规则

版本常量在 `app/build.gradle.kts` 顶部：

```kotlin
val RELEASE_VERSION_NAME = "1.1.4"   // 正式版版本名
val RELEASE_VERSION_CODE = 12        // 正式版 versionCode
val DEBUG_VERSION_NAME = "1.1.38"    // 调试版版本名
val DEBUG_VERSION_CODE = 47          // 调试版 versionCode
```

两条版本线独立，不要混用：

- **铁律：非必要不要触发调试版构建。**
  - 没有修改 App 代码（Kotlin、Android 资源、Manifest、依赖、构建脚本）时，**不要** bump `DEBUG_VERSION_NAME/CODE`，不要为了“验证规则”或“让 CI 跑起来”去改代码、加测试文件或制造非规则路径。
  - 规则更新走 `main` 分支 + URL 热更新，不通过 APK 构建分发；只在规则文件与版本引用里改，不碰 App 版本。
  - 只有确实改了 App 代码，或明确需要发布新调试包时，才按第 6 节 bump `DEBUG_*` 并触发构建。

- **只在 dev 上改 App 代码/验证**（不适用于纯规则改动）
  - `DEBUG_VERSION_CODE` +1；必要时 `DEBUG_VERSION_NAME` +0.0.1。
  - 推送 `dev` 触发 Android CI，成功后覆盖 `debug` release。
- **准备正式版**
  - `RELEASE_VERSION_CODE` +1，`RELEASE_VERSION_NAME` +0.0.1。
  - 在 `CHANGELOG.md` 写同名段落：`## v<版本名>+<code>`；`scripts/release_notes.py` 读不到会直接失败。
  - 把改动合并/带到 `main` 后推送；正式版 tag 已存在时发布步骤会主动失败，绝不允许用旧版本号覆盖资产。
- **只改规则包**
  - 不需要改 App 版本号（规则是热更新数据）。
  - 但**官方订阅源读的是 `main`**；只推 `dev` 用户检测不到规则更新。
  - 不要触发调试版构建，不要因为规则改动改任何 App 代码或 `DEBUG_*`。
- **调试包版本不 bump 的后果**
  - 即使 CI 重新上传了 `app-debug.apk`，调试版 App 的更新器按 `skipflow-code` 比较，仍会判定“已是最新”。

## 3. Android CI（`.github/workflows/android.yml`）实际流程

触发：push `main`/`dev`、PR、`workflow_dispatch`；`site/**`、`docs/**`、`**/*.md` 变更被 `paths-ignore` 忽略。

### 3.1 gate：判断是不是“纯规则推送”

`gate` 计算本次变更文件。如果变更**只**落在以下路径：

- `rules/`
- `app/src/main/assets/rules/`
- `README.md`
- `site/index.html`
- `scripts/check_rule_versions.py`
- `.github/workflows/rules-publish.yml`
- `.github/workflows/rule-version-check.yml`

则 `should_build=false`，**整个 build job 跳过**：不跑单测、不重签、不编 APK、不发 Release。

因此：

- 纯规则推到 `main` → 由 `rules-publish.yml` 负责签名，`android.yml` 不构建。
- 纯规则推到 `dev` → `android.yml` 跳过 build，**不会自动重签**也不会生成新调试包。这是期望行为：规则验证用本地回放/订阅更新即可，**不要**为了触发构建而加入非规则改动、bump `DEBUG_*` 或手动 `workflow_dispatch`。

### 3.2 build job 步骤顺序

1. checkout，安装 JDK 17、Android SDK 36。
2. 解出调试签名密钥（`CI_KEYSTORE_BASE64` 等 secrets）；`main` 或手动触发时再解出正式签名密钥（`RELEASE_KEYSTORE_BASE64` 等）。解不出正式密钥会直接失败，不产出未签名正式版。
3. `Auto-sign rules if needed`：如果存在 `RULE_SIGNING_KEY`，执行 `python3 scripts/sign_rules.py`。**`dev` 分支上若 `.sig` 有变化，会自动 commit 并 push 回 `dev`**（commit message `chore: auto-sign updated rules [skip ci]`）。
4. 单测：

   ```bash
   gradle :core:rules:test :app:testDebugUnitTest :capture:testDebugUnitTest --no-daemon --stacktrace
   ```

5. 校验规则资产：`rules/*.json` 与 `app/src/main/assets/rules/*.json` 逐字节一致，两份 `.sig` 也逐字节一致且非空。
6. `gradle assembleDebug`；`main` 或 `workflow_dispatch` 额外 `gradle assembleRelease`。
7. `apksigner verify` 校验签名，上传 `app-debug` artifact。
8. **`dev` 或 `workflow_dispatch`**：发布滚动调试版到 tag `debug`，覆盖 `app-debug.apk`；正文写入：
   - `skipflow-version: <DEBUG_VERSION_NAME>`
   - `skipflow-code: <DEBUG_VERSION_CODE>`
   - 保留原正文里的 `capture-version:` / `capture-code:`，不能冲掉采集器标记。
9. **`main`**：发布正式版，tag 为 `v<RELEASE_VERSION_NAME>+<RELEASE_VERSION_CODE>`，资产 `app-release.apk`；正文从 `CHANGELOG.md` 提取并追加 `skipflow-version` / `skipflow-code`。**tag 已存在则失败**。
10. 失败时上传 `build-reports` artifact。

注意：`workflow_dispatch` 在任意分支都会走调试发布步骤，并会尝试编译 release；手动触发前确认分支和版本号。

## 4. 官方规则包发布流程（重点）

### 4.1 规则文件是双份 + 签名 sidecar

- 规范源：`rules/<包名>.json`
- APK 内置副本：`app/src/main/assets/rules/<包名>.json`
- 两份必须逐字节一致；对应 `.sig` 也必须逐字节一致。
- 官方源客户端地址指向 `main` 分支：

  ```text
  https://cdn.jsdelivr.net/gh/20f11c/skipflow@main/rules/com.phoenix.read.json
  https://cdn.jsdelivr.net/gh/20f11c/skipflow@main/rules/com.ss.android.ugc.aweme.json
  ```

  镜像/回退会读 raw `main`。**只推在 `dev` 上的规则，客户端订阅更新不会看到。**

- 规则包版本格式：`YYYY.MM.DD`，同一天多次更新追加 `.1`、`.2`；必须大于客户端已缓存版本才会被选中。
- 私有签名密钥只在 GitHub Secret `RULE_SIGNING_KEY`，**不入库，本机没有**。不要手工伪造 `.sig`；让 CI 重签。

### 4.2 改规则的步骤

1. 改 `rules/<pkg>.json`。
2. 把同一内容复制到 `app/src/main/assets/rules/<pkg>.json`。
3. 升级规则包 JSON 的 `version`，并同步更新：
   - `README.md` 规则表里的版本号
   - `site/index.html` 对应的 `sf-ver`
4. 本地能跑的话执行：

   ```bash
   python3 scripts/check_rule_versions.py
   ```

5. 检查 `SafeRegex` 限制（`core/rules/.../SafeRegex.kt`）：
   - 单条规则 `regex` 最多 16 条
   - 单条 pattern ≤256 字符
   - 单条 pattern 最多 6 个量词
   - 拒绝相邻重叠量词、多个量化 `.`、带量词分组、反向引用、lookaround、超大 `{m,n}` 等
   - 超限的规则会被 `RuleParser` **整条丢弃**，并在订阅详情/订阅页显示 warning；不是“没匹配到”，是规则没加载。
6. 规则改动**不要**推 `dev` 生成调试包，**不要** bump `DEBUG_VERSION_*`，也**不要**改 App 代码/测试来让 gate 放行构建。本地验证直接用捕获 JSON 回放规则或跑规则解析单测即可；订阅端会从 `main` 的 URL 拉取新规则。
7. **发布给所有订阅用户**：把规则改动同步到 `main`（只带规则相关文件）：

   ```bash
   git fetch origin
   git switch -C main origin/main
   git checkout origin/dev -- \
     rules/com.phoenix.read.json rules/com.phoenix.read.json.sig \
     rules/com.ss.android.ugc.aweme.json rules/com.ss.android.ugc.aweme.json.sig \
     app/src/main/assets/rules/com.phoenix.read.json app/src/main/assets/rules/com.phoenix.read.json.sig \
     app/src/main/assets/rules/com.ss.android.ugc.aweme.json app/src/main/assets/rules/com.ss.android.ugc.aweme.json.sig \
     README.md site/index.html
   git commit -m "fix(rules): ..."
   git push origin main
   ```

   不要为了发规则把整条 `dev` 分支（含 UI/代码/版本常量改动）直接 merge 到 `main`：那会触发 Android CI 走正式版发布路径，且可能因正式版 tag 已存在而失败。

8. `main` 推送后核对：

   ```bash
   gh run list --branch main --limit 5
   gh run watch <run-id> --exit-status --interval 10
   ```

   `Publish rules` 应 success。它会用仓库 Secret 给规则重签，并把 `.sig` 变化自动 commit 回 `main`（`chore: auto-sign published rules [skip ci]`）。如果 `Publish rules` 失败，订阅用户拿不到有效新规则。

## 5. 正式版发布步骤

1. `dev` 上的改动已验证、CI 绿。
2. 在 `dev`（或发布分支）上：
   - bump `RELEASE_VERSION_NAME`（`+0.0.1`）
   - bump `RELEASE_VERSION_CODE`（`+1`）
   - 写 `CHANGELOG.md` 对应 `## v<VER>+<CODE>` 段落
3. 把改动合入/同步到 `main` 并 push。
4. Android CI 的 build job 会：
   - 跑核心/主 App/采集器单测
   - 校验规则资产与签名
   - 编 debug + release APK
   - 校验签名
   - 发布 `v<VER>+<CODE>` Release，资产 `app-release.apk`
5. 用 `gh release view v<VER>+<CODE>` 和 `gh run list --branch main` 确认；tag 冲突时先 bump 版本再重试。
6. 正式版 App 检查 GitHub Release 的 `latest`；正文里的 `skipflow-version` / `skipflow-code` 是更新器优先读取的版本标记。

## 6. 调试版发布步骤

1. 在 `dev` 上改代码。
2. 修改 `app/build.gradle.kts`：`DEBUG_VERSION_CODE` +1，必要时 `DEBUG_VERSION_NAME` +0.0.1。**仅当 App 代码确有改动时才执行；纯规则改动不要触发此流程。**
3. push `dev`。
4. Android CI 成功后会覆盖 prerelease tag `debug`：
   - 资产 `app-debug.apk`
   - body 含 `skipflow-version` / `skipflow-code`（并保留 `capture-version` / `capture-code`）
5. 调试版 App（`com.skipflow.app.debug`）更新器检查 tag `debug`；如果用户说“检测不到新版本”，先看：
   - build 是否还在 `in_progress` / 失败在单测
   - Release body 是否真的写入了新的 `skipflow-version/code`
   - 是否 bump 了 `DEBUG_VERSION_CODE`
6. 固定下载：`https://github.com/20f11c/skipflow/releases/download/debug/app-debug.apk`

## 7. 采集器发布流程

- 仅手动触发：`gh workflow run capture-compile.yml --ref dev`
- 它会先跑 `:core:rules:test`，解 `CAPTURE_KEYSTORE_*` 密钥，编 `:capture:assembleDebug`，验签后写入同一个 `debug` release：
  - 资产 `capture-debug.apk`
  - body 更新 `capture-version` / `capture-code`，并保留 `skipflow-version` / `skipflow-code`
- 采集器和主调试版共用 `debug` release，但版本标记是两套，不要互相覆盖。

## 8. 常用核对命令（优先 `gh`）

```bash
cd /root/workspace/skipflow

# 最近 CI
gh run list --branch dev --limit 5
gh run list --branch main --limit 5
gh run watch <run-id> --exit-status --interval 10

# 看某次失败
gh run view <run-id> --log-failed

# 看 debug release 版本/资产/正文
gh release view debug --json publishedAt,body,assets \
  --jq '.publishedAt, .body, (.assets[] | .name + " " + (.size|tostring) + " " + .updatedAt)'

# 手动发规则发布 workflow（正常 push main 即可触发）
gh workflow run rules-publish.yml --ref main
```

无鉴权 `api.github.com` 匿名额度很快会用尽，之前就吃过 403/429 的亏；查 CI/Release 直接用 `gh`。

## 9. 这次踩过的坑（避免重复调查）

- `SafeRegex` 曾把官方抖音促销券规则整条丢弃：旧限制 `MAX_PATTERNS=8 / MAX_QUANTIFIERS=4`；规则有 9 条正则且含 5 个量词的正则 → `RuleParser` 整条规则丢弃。现已放宽到 **16 条 / 6 个量词**，并加了 `OfficialRulesAssetTest` 回归测试。出问题时先看 `SafeRegex.kt` 当前常量和 `pkg.warnings`。
- `dy-ad-badge` 原来 `action: "none"` 只打广告标记不动作；红果 `ad-badge` 也已改为 `swipeUp`。改规则时别把“仅识别”当“会跳过”。
- `end-card-continue` 曾会把带「广告」角标的页面按片尾续播处理；已加 `exclude: ["广告"]`。
- 纯规则 push 到 `main` 会跳过 APK 编译，但会触发 `rules-publish.yml`；纯规则 push 到 `dev` 不会重签也不会出新调试包。
- 调试版和正式版更新器读的是不同 Release 标记；`workflow_dispatch` 也会发布 debug release，别在错误分支上误触发。
- 规则包本地 `pytest`/单测会因 `.sig` 未重签失败是正常的；CI 会先重签，不要手改 `.sig`。
- **不要为纯规则改动重复触发调试版构建**：规则通过 `main` 上的 JSON URL 热更新，与 APK 版本无关。曾多次因为只改规则就 bump `DEBUG_*` 触发 1.1.36/1.1.37 等构建，这是无效构建；除非改了 App 代码，否则不要动 `DEBUG_VERSION_*`。
- **确认等待卡住（曾导致规则反复“判据命中…持续确认中”却永不执行）**：旧逻辑在规则漏读一帧时不安排补扫，且 `CONFIRM_MISS_GRACE_MS=700` 小于部分规则的 `confirmMs=800`；下一次事件往往已超过宽限期，计时被清零后从头再来。现已把宽限提到 `2000ms`，并在宽限内按 `250ms` 安排补扫（`RuleEngine` + `RuleConfirmationTracker.graceRemainMs`）；这属于 App 代码修复，改后必须发新调试包，不能只改规则。
