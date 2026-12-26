# Android 项目规范

执行 Android 任务前必须同时读取本文件和 `/Users/mac/Documents/project/TEIM/AGENTS.md`。通用要求按根规范执行，以下为 Android 专项要求。

## Android 唯一工作目录

- 叙音坊、白羽及共用代码只在 `/Users/mac/Documents/project/TEIM/TUIKit_Android` 的 `main` 开发、测试、签名和出包。Android Studio 打开 `chat/demo`。不自行创建分支或工作树，不使用迁移前目录、历史备份或临时副本，不用旧配置覆盖现有配置。
- 写入或构建前用 `git rev-parse --show-toplevel`、`git branch --show-current`、`git remote get-url origin` 确认目录、分支和仓库 `https://github.com/luoshen6698/TUIKit_Android.git`。来源不符时停止写入和构建。
- 用 `git status --short --branch` 检查已有改动。对比 `git rev-parse HEAD`、`git ls-remote origin refs/heads/main` 和 TEIM 根目录的 `git ls-tree HEAD TUIKit_Android`。发现差异先核对原因，保留未提交和未合入成果。

## 日常开发与客户反馈

- 叙音坊厂商渠道用 `brands/xuyinfang`，叙音坊IM 通用版用 `brands/xuyinfangim`，白羽用 `brands/baiyu`。分别核对品牌资源、包名、签名、推送和隐私协议。共用代码或构建工具变更验证两个品牌。私钥和厂商配置不得提交。
- 开发验证可用本次未提交修改。运行 `python3 tools/build_android_brand.py --brand <品牌> --channel <渠道> --mode debug` 会执行所选品牌的 App 单测和开发构建。按影响补测相关模块及实际流程，正式出包的提交一致性要求只用于正式交付。
- 排查客户反馈时，按需核实品牌、机型、系统、应用版本和渠道。区分应用内收发、后台推送与系统通知显示，按反馈的前台、后台或锁屏状态复测。厂商推送和后台能力用对应渠道的包及适用真机验证，注明未覆盖范围。
- 升级问题优先验证从客户原版本覆盖安装后的登录状态、聊天记录和未发内容。回复仅在确有影响时提及品牌、可见版本号和渠道，测试包不能当作客户可下载的正式更新。

## GitHub 与 TEIM 子模块同步

1. 开发验证通过后，按根规范提交本次 Android 修改，推送到 Android 的 `origin/main`，核对本地 `main` 与实时远端完整 SHA 一致。
2. 协调在用任务，确认主仓库无其他任务写入、Android 工作区无人占用。在 TEIM 根目录复核 `main`、已有修改和远端版本。用 `git -C TUIKit_Android status --short --branch` 确认子模块干净且仍在 `main`。
3. 用 `git add -- TUIKit_Android` 暂存引用，检查 `git diff --cached --submodule=short -- TUIKit_Android` 指向已上传的 Android 提交。只提交本次核准的路径，推送 TEIM 的 `main`。引用已一致时不制造空提交。
4. 核对 TEIM 的 `git rev-parse main` 与 `git ls-remote origin refs/heads/main` 一致。另核对 `git ls-tree HEAD TUIKit_Android`、`git -C TUIKit_Android rev-parse HEAD` 和 `git -C TUIKit_Android ls-remote origin refs/heads/main` 三者的 Android SHA 一致。受阻时分别说明两仓库进度，禁止通过强制检出、重置、分离 HEAD 或忽略子模块变更消除差异。

## 双品牌正式出包

- 显式设置核准的 `VERSION_NAME`、`VERSION_CODE` 和 `XINGDUN_OFFLINE_PUSH_ENABLED`。叙音坊 `com.xuyinfang.app` 仅支持 `huawei`、`honor`、`xiaomi`、`oppo`、`vivo`，调试及正式构建均须显式指定厂商。叙音坊IM `com.sparuscorp.xuyinfangim` 仅支持 `universal`。白羽仅支持 `universal` 且须关闭厂商推送。
- 在 Android 根目录运行 `python3 tools/build_android_brand.py --brand <品牌> --channel <渠道> --mode release --commit <40位提交>`。默认执行所选品牌的正式版单测与构建。构建前后实时核对核准提交、本地 `main` 和 GitHub `origin/main`。源码未提交、版本不一致、网络异常或校验失败时停止，保留现场，不用缓存代替远端核对，不自动拉取或覆盖文件。
- 确认本轮实际执行 R8 代码压缩。出现 R8 警告、跳过压缩、全局屏蔽警告或推送配置与渠道不符时停止交付。升级 TIMPush 时核对华为、荣耀桥接库保留规则及 vivo 栈映射。
- **双品牌入口。** 在 `chat/demo/app/build/outputs/apk/brands/<品牌>/<渠道>/` 核对本次导出的同名 `.apk` 和 `.json`，文件名包含品牌、版本、构建号和渠道。
- **叙音坊兼容入口。** `python3 tools/build_xuyinfang_release.py --commit <40位提交> --source-only` 只检查来源。正式构建设置 `XINGDUN_RELEASE_CHANNEL` 后去掉 `--source-only`，沿用默认单测和构建任务。此入口核对 `chat/demo/app/build/outputs/apk/xuyinfang/release/` 中的 `app-xuyinfang-release.apk` 与 `xuyinfang-release-source.json`。
- 交付或安装前核对所用入口的来源记录，确认 `commit`、`originMain`、品牌及配置、包名、版本、渠道、签名、`offlinePush`、`r8Checked` 和 APK 的 SHA-256。切换渠道须重新构建。校验失败不得交付残留文件，保留待交付的签名包及匹配记录。
