# android/libs

第三方二进制依赖，`build.sh` 在 javac / d8 阶段直接引用，随仓库附带以保证离线可构建。

| 文件 | 来源 | 许可 |
| --- | --- | --- |
| `shizuku-api.jar` | [Shizuku API](https://github.com/RikkaApps/Shizuku-API)（`dev.rikka.shizuku:api`，RikkaApps） | Apache-2.0 |

说明：

- 该 jar 用于以 Shizuku 的 shell 身份读取系统剪切板（Android 10+ 的后台读取限制）。
- jar 内没有写入版本号；需要核对或升级时，请从官方 Maven / GitHub 取同版本 jar 覆盖本文件。
- Apache-2.0 全文见 <https://www.apache.org/licenses/LICENSE-2.0>；应用内「关于 → 开源许可证」同时列出 Shizuku API。
