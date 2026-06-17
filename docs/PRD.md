# Java Transformer 源码运行时 PRD

## 状态

- 文档状态：重写
- 目标读者：项目维护者、后续实现/评审代理
- 范围：运行时 Java 源码 transformer 的最小可行方案

## 背景 / 问题

当前需求是：把 ClassTransform 格式的 Java 源文件，在运行时按需发现、编译并应用到目标类上。

核心诉求不是扩展出一套复杂管理层，而是以 **单个全局 TransformerManager** 为中心，周围配少量扫描、缓存、编译和 provider 辅助流水线。

## 目标

- 使用 ClassTransform 格式的 Java source 文件。
- 采用全局视角、直接流转、不过度封装的 TransformerManager 设计。
- 以函数式 / 数据流风格组织外围流程。
- 只保留一个全局 TransformerManager。
- 启动时扫描源码元数据，但不批量编译全部 transformer。
- 只有在目标类实际需要 transformer 时才懒编译。
- 源码变化不要求自动热重载，重启可接受。
- 缓存以 source hash 为主，但必须区分目标 loader identity / context。
- 支持 target-loader-only dependency：transformer 源码可引用仅当前目标 loader 可见的类。
- 编译失败默认跳过该 transformer，清晰记录日志，继续处理其他 transformer。
- strict / debug fail-fast 保留为后续扩展；MVP 默认跳过失败 transformer 并继续。

## 非目标

- 不引入 per-loader TransformerManager。
- 不引入复杂的 LoaderContext 层级模型。
- 不把运行时方案做成重型插件框架。
- 不要求 source 变更自动刷新到已运行实例。
- 不以读取受保护 transformer 内容作为验证方式。

## 核心决策

- **中心是全局 TransformerManager**：它负责最终执行 transform。
- **外围是最小管道**：扫描、索引、缓存、懒编译、class bytes 提供都只是辅助。
- **启动只建索引，不全编译**：减少启动期开销。
- **按需编译**：只有命中目标类时才编译对应 transformer。
- **loader 仍是关键维度**：同一 source hash 在不同目标 loader 下不能盲目复用。
- **目标 loader 可见性优先**：ECJ 解析时必须把当前目标 loader 的可见类，加上插件 / ClassTransform API 视图，一起纳入 classpath。
- **隔离机制已选定**：运行时 transformer 使用确定性的生成二进制名隔离 loader/cache 域，避免单个全局 `TransformerManager` 内的同名注册互相覆盖。
- **ECJ 隔离已落地**：主插件由 ja-netfilter bootstrap 加载，因此 ECJ 只放在嵌套 `META-INF/janet/ecj/ecj-runtime.jar` 中，由专用 child-first `URLClassLoader` 加载，避免 `org.eclipse.jdt` 出现在主 root / runtime 路径。
- **ECJ 资源同 loader 可见**：`DefaultProblemFactory` 与 `org/eclipse/jdt/internal/compiler/problem/messages.properties` 必须从同一个隔离 loader 解析，诊断不依赖目标 TCCL。

## MVP 需求

1. **源码扫描**
   - 扫描配置的 transformer source 根目录。
   - 读取 transformer 类名、目标类名、源路径、基础诊断信息。
   - 建立目标类到 transformer 元数据的索引。

2. **目标匹配**
   - 目标类进入 transform 流程时，先用启动期建立的索引判断是否命中。
   - 源码新增、删除、重命名、retarget 后的重新匹配通过重启或显式 re-scan 后的 snapshot 替换实现。

3. **懒编译**
   - 仅对命中的 transformer 做 ECJ 编译。
   - 编译 classpath 包含：当前目标 loader、插件 loader、ClassTransform API 可见内容。
   - 允许 transformer 引用目标 loader-only 的依赖类。

4. **执行**
   - 编译成功后以生成的唯一 transformer 二进制名注册到全局 TransformerManager。
   - 由 TransformerManager 完成最终 transform 应用。

5. **缓存**
   - 以 source hash 为主键基础。
   - 必须叠加目标 loader identity / context 作为区分维度。
   - 失效条件至少包括 source 变更、目标映射变更、诊断状态变化。

## 流水线流程

1. 启动扫描 source metadata。
2. 建立 transformer → target index。
3. 目标类触发 transform。
4. 先查索引，再查缓存。
5. 命中且未编译时，懒编译。
6. 编译成功后注册到全局 TransformerManager。
7. TransformerManager 执行 transform。
8. 返回结果或 `null`。

## 缓存与懒编译语义

- 缓存键不能只看 source hash。
- 同一 source 在不同 target loader 下可能需要不同解析结果。
- 只要 target loader 或 context 不同，就必须视为不同缓存域。
- 编译缓存、注册幂等和 transform 分发是不同键：编译看 source fingerprint / target loader / 编译可见性 / metadata fingerprint；注册看 source fingerprint / target / loader / 生成二进制命名空间；分发看规范化目标类名 / target loader。
- 编译产物可复用，但前提是 loader 视图兼容且索引未失效。
- 发现 source / metadata 变化后，只需让后续请求看到新结果；不要求热刷新旧实例。

## 当前实现记录

- 插件入口支持兼容配置键 `transformerJavaSources` 与 `transformerCompileOutputDir`。
- `transformerJavaSources` 指向显式 `.java` 源文件列表时，以这些文件建立 snapshot；未配置时使用 `<config-dir>/transformers` 递归扫描。
- `transformerCompileOutputDir` 未配置时默认为 `<config-dir>/transformers/.compiled`；已配置时相对 `<config-dir>` 解析。
- ECJ 运行时打包在 `META-INF/janet/ecj/ecj-runtime.jar`；主 shadow jar root 不包含 `org/eclipse/jdt/**` 或 `settingdust/janet/classtransform/compile/isolated/**`。
- 首次命中目标类并需要编译时，运行时把嵌套 ECJ jar 提取到 `transformerCompileOutputDir` 兄弟目录下的 `.janet-ecj-runtime-cache/<plugin-version>/<sha256>/ecj-runtime.jar`，复用前校验 SHA/大小，损坏时用新临时文件原子替换。
- 主运行时通过反射调用 `settingdust.janet.classtransform.compile.isolated.IsolatedEcjCompilerFacade`，边界只传递 JDK map/list/string/boolean/integer/byte-array 与 `ClassLoader` 句柄，不让 ECJ 或隔离 DTO 类型跨 loader。
- 编译输出目录不得包含显式配置的 transformer Java 源文件，避免输出目录与输入源边界混淆。
- MVP 已覆盖启动扫描、显式 re-scan、目标命中懒编译、生成唯一二进制名隔离、target-loader-only 依赖、默认失败跳过继续、并发/幂等注册和多目标 transformer 行为。

## 失败行为

- 默认模式：单个 transformer 编译失败时跳过它，继续处理其他 transformer。
- 失败必须有清晰日志，便于维护者定位 source / loader / dependency 问题。
- strict / debug fail-fast 仍为后续扩展；MVP 未暴露用户可配置开关。
- 不应因个别 transformer 失败阻断整个运行时流水线。

## 手动验证

- 使用安全的测试 transformer 验证，不依赖受保护 transformer 内容。
- 通过可观察行为确认结果：日志、返回值、字段变化、字节码效果。
- 需要时可用 fake / recording Instrumentation 直接调用 transform。
- `verifyShadowJarEcjIsolation` 验证嵌套 ECJ runtime jar 存在、包含 `DefaultProblemFactory` / `messages.properties` / 隔离 facade，并拒绝主 jar root 或主 class 常量池中的 ECJ 链接。
- 常用验证命令：`./gradlew.bat --no-daemon --max-workers=1 shadowJar verifyShadowJarEcjIsolation`、`./gradlew.bat --no-daemon --max-workers=1 build -x test`，以及针对 `*IsolatedEcj*`、`*Ecj*`、`*InstrumentationSourceRuntimeTest`、`*ClassTransformPluginTest` 的定向测试。
- 已知限制：Windows / opencode 会话下完整 `cleanTest test` 可能超过超时窗口；当前以定向套件与 archive guard 作为主要回归证据，完整套件留给更长本地运行或 CI。
- 若需确认保护边界，只检查文件状态，不读取或对比受保护文件内容。

## 开放问题 / 后续工作

- 是否需要额外的运行时诊断视图，展示索引、缓存和 loader 视图状态。
- 是否要正式支持纯预编译 transformer 的轻量模式。
- 日志格式是否需要固定到可断言级别。

## 术语表

- **TransformerManager**：ClassTransform 的最终执行器。
- **Source metadata**：transformer 类名、目标类名、路径、诊断等索引信息。
- **Source hash**：用于判断源码是否变化的摘要。
- **Target loader identity / context**：当前目标类所属 loader 及其可见性环境。
- **Target-loader-only dependency**：只对当前目标 loader 可见、但对插件侧不可见的依赖类。
- **Lazy compile**：只在目标类真正需要 transformer 时才编译。
