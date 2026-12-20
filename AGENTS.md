# Android 主分支协作规则

## Android 唯一工作目录

- 叙音坊、白羽及共用代码的开发、更新、优化、修复、测试、构建、签名和打包统一在 **`/Users/mac/Documents/project/TUIKit_Android-xuyingfang` 的 `main`** 进行。不得自行新建分支或工作树。多品牌改造完成后另行实施目录迁移，迁移完成前仍使用此路径。
- 如果从 `/Users/mac/Documents/project/TEIM/TUIKit_Android` 进入任务，先转到上述独立目录。该子模块仅用于只读对照、锁定和同步已推送的提交，禁止在其中编辑源码、运行测试、构建、打包或创建提交。不要在两个目录间复制推送或签名配置。
- 写入或构建前用 `git rev-parse --show-toplevel` 和 `git branch --show-current` 核对实际仓库根目录和分支，检查已有修改、完整 SHA 和实时 `origin/main`，确认包含上一项交付。目录缺失或来源不符时停止，不得退回子模块或其他副本。
- 切换、提交或推送前必须保留并排除用户已有的未提交改动；旧功能分支仅在确认其有效提交已包含于 `main` 后再按用户指示处理，不得自行删除。

## GitHub 与 TEIM 子模块同步

1. 验证通过后，仅提交本次范围内的改动，推送到独立仓库的 `origin/main`。确认本地 `main` 与实时远端完整 SHA 一致后才能更新 TEIM 引用。
2. 按 `/Users/mac/Documents/project/TEIM/AGENTS.md` 第 7 节取得主仓库写入窗口。确认子模块干净且无其他任务占用，将其检出到上述 SHA，提交 TEIM 的 `TUIKit_Android` 引用变更并推送 TEIM 的 `main`。不得强制覆盖已有修改。
3. 复核 TEIM 本地与实时远端完整 SHA 一致，并在 TEIM 根目录确认 `git ls-tree HEAD TUIKit_Android` 和 `git -C TUIKit_Android rev-parse HEAD` 均指向核定的 Android 提交。只读任务或引用已一致时不制造空提交。

## 叙音坊渠道出包

- 固定出包来源为 `/Users/mac/Documents/project/TUIKit_Android-xuyingfang` 的 `main`。TEIM 的安卓子模块用于锁定引用和对照，不作为渠道出包目录。
- 指定核准的 40 位提交。只检查来源及正式构建前后，出包脚本均实时查询 GitHub 的 `refs/heads/main`。指定提交、本地 `main` 的 HEAD 与远端必须一致。发现未提交源码、提交不一致、网络失败或远端响应异常时停止，不使用本地缓存替代，不自动拉取或覆盖工作区。先核对差异并同步，再重新出包。保留已有非构建资料。

  ```sh
  python3 tools/build_xuyinfang_release.py --commit <40位提交> --source-only
  XINGDUN_RELEASE_CHANNEL=xiaomi VERSION_NAME=1.0.0 VERSION_CODE=1 \
    python3 tools/build_xuyinfang_release.py --commit <40位提交> :app:assembleRelease
  ```

- 正式出包须显式使用 `:app:assembleRelease` 或使用脚本默认任务。脚本强制重新执行 R8，发现警告、跳过压缩、全局屏蔽警告、成品推送组件或配置不符合渠道要求时停止。升级 TIMPush 时核对华为和荣耀桥接库的保留规则及 vivo 栈映射处理。
- 出包后核对同目录的 `xuyinfang-release-source.json` 中的 `commit`、`originMain`、`offlinePush`、`r8Checked`、渠道、包名、版本和 APK 哈希，再复制或安装对应 APK。构建后复核失败时不得交付残留 APK。切换渠道须重新构建并校验本轮产物。

## 任务记录与验收资料

- 默认以最终回复记录任务结果、实际验证情况、版本和交付路径；普通开发、构建、测试或安装任务不自动另写整套验收记录，不按任务名称或日期反复新建验收、证据或归档文件夹。
- 优先引用工具已有的日志、测试报告和构建输出位置。确需落盘记录时，复用项目已有的指定位置，只保存或追加最少的相关信息，不重复复制整套日志、截图、JSON、XML 和测试报告。
- 只有用户明确要求，或本仓库已有的具体发布、部署、合规归档规范明确要求时，才另写持久化记录；只有要求明确需要独立目录时，才新建验收或归档文件夹。笼统的验证或可追溯要求不构成每次新建目录的依据。
- 工具正常产生的临时工作目录与构建输出不作为每任务一套的长期验收资料；按实际用途清理可重新生成的临时产物，保留仍需交付的签名包。现有记录、验收资料和历史文件夹不因本规则调整而自动删除。
