# Android 主分支协作规则

执行 Android 任务前，同时读取本文件和 TEIM 根目录的 `/Users/mac/Documents/project/TEIM/AGENTS.md`。沟通与客户反馈、语言与界面、环境清理、版本管理及九条专业开发与质量保障规范按根目录执行。以下是 Android 专项要求。

## Android 唯一工作目录

- 叙音坊、白羽及共用代码的开发、更新、优化、修复、测试、构建、签名和打包统一在 **`/Users/mac/Documents/project/TEIM/TUIKit_Android` 的 `main`** 进行。Android Studio 打开此目录下的 `chat/demo`。不得使用迁移前独立目录、历史备份或临时副本，不自行新建分支或工作树。
- 写入或构建前用 `git rev-parse --show-toplevel` 和 `git branch --show-current` 核对实际根目录及分支。用 `git remote get-url origin` 确认仓库为 `https://github.com/luoshen6698/TUIKit_Android.git`。检查 `git status --short --branch`，对比 `git rev-parse HEAD`、`git ls-remote origin refs/heads/main` 和 TEIM 根目录的 `git ls-tree HEAD TUIKit_Android`。路径或分支不符时停止写入和构建，提交不一致先核对差异。保留用户修改、历史工作树及未合入成果。
- 叙音坊使用 `brands/xuyinfang`，白羽使用 `brands/baiyu`。品牌资源、包名、签名、推送与隐私协议分别核验。共用代码或构建工具变更要验证两个品牌。禁止复制历史配置覆盖现有文件，私钥和厂商配置不得提交。

## Android 客户反馈与验收

- 从客户材料先辨认品牌、机型、系统版本、应用版本和安装渠道，只补问影响复现的缺项。涉及消息或通知时，区分应用内收发、后台推送和系统通知显示，按客户当时的前台、后台或锁屏状态复测。
- 核对实际安装包与被测版本。涉及厂商推送、后台运行等设备能力时，用对应渠道和适用真机验证，注明未覆盖的机型或渠道。更新相关问题优先检查从客户原版本覆盖升级后，登录状态、聊天记录和未发内容是否符合预期。
- 给客户的回复使用实际品牌名和可见版本号。需要更新时先核实对应渠道已可下载，再给出入口、操作和预期结果。仅有测试包或提交记录时说明尚未确认客户可用，不把测试包当作正式更新。

## GitHub 与 TEIM 子模块同步

1. 验证通过后，仅提交本次范围内的改动，推送到 Android 的 `origin/main`，复核本地 `main` 和实时远端完整 SHA 一致。
2. 先协调在用任务，确认没有其他任务写入主仓库或占用 Android 工作区。在 `/Users/mac/Documents/project/TEIM` 确认主仓库当前为 `main`，复核已有修改及远端版本。用 `git -C TUIKit_Android status --short --branch` 确认子模块干净且仍在 `main`。用 `git add -- TUIKit_Android` 暂存引用，核对 `git diff --cached --submodule=short -- TUIKit_Android` 指向上一步已上传的提交。只提交本次核准的改动，再推送 TEIM 的 `main`。
3. 在 TEIM 核对 `git rev-parse main` 与 `git ls-remote origin refs/heads/main` 的完整 SHA 一致。另核对 `git ls-tree HEAD TUIKit_Android`、`git -C TUIKit_Android rev-parse HEAD` 和 `git -C TUIKit_Android ls-remote origin refs/heads/main` 三者的 Android SHA 一致。
4. 任一步受阻时说明哪个仓库已上传、哪个仍待同步。禁止用强制检出、重置、切换为分离 HEAD 或忽略子模块变更消除差异。只读任务或引用已一致时不制造空提交。

## 双品牌出包

- 从上述唯一工作目录运行 `python3 tools/build_android_brand.py --brand <品牌> --channel <渠道> --mode release --commit <40位提交>`。显式指定本次核准的 `VERSION_NAME`、`VERSION_CODE` 和推送开关 `XINGDUN_OFFLINE_PUSH_ENABLED`。叙音坊支持通用包与华为、荣耀、小米、OPPO、vivo 渠道，白羽当前仅支持 `universal` 且关闭厂商推送。核对 `chat/demo/app/build/outputs/apk/brands/<品牌>/<渠道>/` 内的 APK 与来源记录，检查包名、版本、渠道、签名、品牌配置、推送、R8 和哈希。
- 指定核准的 40 位提交。只检查来源及正式构建前后，出包脚本均实时查询 GitHub 的 `refs/heads/main`。指定提交、本地 `main` 的 HEAD 与远端必须一致。发现未提交源码、提交不一致、网络失败或远端响应异常时停止，不使用本地缓存替代，不自动拉取或覆盖工作区。先核对差异并同步，再重新出包。保留已有非构建资料。

  叙音坊兼容入口示例，先设置核准的提交和版本环境变量。

  ```sh
  python3 tools/build_xuyinfang_release.py --commit "${APPROVED_COMMIT:?}" --source-only
  XINGDUN_RELEASE_CHANNEL=xiaomi XINGDUN_OFFLINE_PUSH_ENABLED=true \
    VERSION_NAME="${VERSION_NAME:?}" VERSION_CODE="${VERSION_CODE:?}" \
    python3 tools/build_xuyinfang_release.py --commit "${APPROVED_COMMIT:?}" :app:assembleRelease
  ```

- 正式出包须显式使用 `:app:assembleRelease` 或使用脚本默认任务。脚本强制重新执行 R8，发现警告、跳过压缩、全局屏蔽警告、成品推送组件或配置不符合渠道要求时停止。升级 TIMPush 时核对华为和荣耀桥接库的保留规则及 vivo 栈映射处理。
- 出包后核对同目录的 `xuyinfang-release-source.json` 中的 `commit`、`originMain`、`offlinePush`、`r8Checked`、渠道、包名、版本和 APK 哈希，再复制或安装对应 APK。构建后复核失败时不得交付残留 APK。切换渠道须重新构建并校验本轮产物。

## 任务记录与验收资料

- 默认以最终回复记录任务结果、实际验证情况、版本和交付路径；普通开发、构建、测试或安装任务不自动另写整套验收记录，不按任务名称或日期反复新建验收、证据或归档文件夹。
- 优先引用工具已有的日志、测试报告和构建输出位置。确需落盘记录时，复用项目已有的指定位置，只保存或追加最少的相关信息，不重复复制整套日志、截图、JSON、XML 和测试报告。
- 只有用户明确要求，或本仓库已有的具体发布、部署、合规归档规范明确要求时，才另写持久化记录；只有要求明确需要独立目录时，才新建验收或归档文件夹。笼统的验证或可追溯要求不构成每次新建目录的依据。
- 工具正常产生的临时工作目录与构建输出不作为每任务一套的长期验收资料；按实际用途清理可重新生成的临时产物，保留仍需交付的签名包。现有记录、验收资料和历史文件夹不因本规则调整而自动删除。
