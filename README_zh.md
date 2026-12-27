BiliDisc

BiliDisc 是一个适用于 Minecraft 26.2 的 Fabric 模组，它可以将 Bilibili 视频页面录制到自定义音乐唱片上，并通过原版唱片机播放其音频。

功能

- 用纸和黑色染料合成一张空白唱片。
- 右键点击空白唱片，输入 BV 号、AV 号或完整的 bilibili.com 视频 URL。
- 选择分P（多P视频）并将其录制到唱片上。
- 在原版唱片机中播放录制好的唱片；附近的玩家可以听到音频。
- 录制好的唱片会在工具提示中保留原始视频标题和分P信息。
- 可选填写 Bilibili Cookie 以获取更高质量的音频；Cookie 并非必需。
- 客户端设置包括音频质量、预取、HUD、缓存大小和音量。
- 服务端设置包括播放范围、时长限制以及录制/清除权限。
- 可选集成 Mod Menu 以提供设置界面。

环境要求

组件：Minecraft
版本：26.2

组件：Fabric Loader
版本：0.19.3 或更高

组件：Java
版本：25

组件：Fabric API
版本：0.157.0+26.2

组件：Mod Menu（可选）
版本：20.0.5 或更高

构建

Windows：
gradlew.bat build

Linux / macOS：
./gradlew build

模组 jar 会输出到 build/libs/bili-disc-0.1.0.jar。

安装

将 jar 复制到客户端和服务端的 mods/ 目录中，然后重启。音频播放和录制界面在客户端运行；服务端存储唱片数据并协调播放会话。如果只安装了一侧，模组将无法工作。

使用方法

1. 用纸和黑色染料合成一张空白唱片。
2. 右键点击唱片，输入 BV/AV 号或完整的 Bilibili 视频 URL。
3. 选择要录制的分P。
4. 将录制好的唱片放入唱片机。

录制唱片的玩家不需要 Bilibili 账号。没有 Cookie 时，模组会使用匿名音频流；可用质量取决于 Bilibili 和所在地区。

设置

客户端设置保存在游戏目录下的 config/bilidisc-client.json 中，安装 Mod Menu 后可以从 Mod Menu 打开：

- 音频质量：自动、高（192K）、中（132K）或低（64K）。
- 录制后预取：提前下载音频，使首次播放更快开始。
- HUD：显示当前播放状态和下载进度。
- 缓存：缓存大小限制以及清除缓存的按钮。
- 音量：本地播放音量倍率。

服务端设置从服务端配置目录读取。它们控制播放范围、最大录制时长，以及录制/清除是否需要管理员权限。

隐私

- 可选的 Cookie 仅存储在本地机器上，以 SESSDATA 形式保存，每个操作系统用户一个值。
- SESSDATA 仅发送至 api.bilibili.com 用于账号和视频元数据请求。
- 音频 CDN 和头像请求绝不包含 Cookie。
- Cookie 绝不会写入唱片、聊天、服务端数据或日志，也绝不会被上传。
- 服务端绝不联系 Bilibili；它只验证并存储音频描述符。
- Cookie 文件未加密。请像对待密码一样对待它，并在不再需要时从设置界面清除。

限制

- 不支持 b23.tv 短链接；请粘贴完整的 bilibili.com/video/... URL 或 BV/AV 号。
- 播放不是流式的：客户端会先下载并解码完整音频再播放。首次未缓存的播放可能会在下载期间错过开头部分。
- 音频可用性和质量取决于 Bilibili、账号和地区。
- 比较器输出与真实歌曲长度并不完全一致。
- 不支持多账号 Cookie 和自动导入浏览器 Cookie。

项目结构

- src/main/java/com/colin101/bilidisc/BiliDisc.java — 通用模组入口点。
- src/main/java/com/colin101/bilidisc/client/BiliDiscClient.java — 客户端入口点。
- src/main/java/com/colin101/bilidisc/client/ — 界面、客户端音频和 Mod Menu 桥接。
- src/main/java/com/colin101/bilidisc/server/ — 录制和播放会话。
- src/main/resources/fabric.mod.json — 模组元数据和入口点。
- src/main/resources/assets/、src/main/resources/data/ — 模型、纹理、语言文件、配方和唱片机歌曲。

许可证

MIT。参见 LICENSE。