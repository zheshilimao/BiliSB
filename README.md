![Xposed](https://img.shields.io/badge/Xposed%2FLSPosed-module-blue.svg)
[![GitHub Downloads](https://img.shields.io/github/downloads/zheshilimao/BiliSB/total?label=GitHub%20Releases&logo=Android&style=flat&labelColor=F48FB1&logoColor=ffffff)](https://github.com/zheshilimao/BiliSB/releases)
[![License](https://img.shields.io/github/license/zheshilimao/BiliSB?label=license&color=2ea043)](https://github.com/zheshilimao/BiliSB/blob/main/LICENSE)

## B站空降助手

基于 LSPosed（libxposed API 102）的哔哩哔哩空降助手模块，作用域 `tv.danmaku.bili`。使用社区片段数据自动跳过视频中的赞助广告、片头片尾等片段，并支持投票与提交片段。

## 功能

**自动跳过**：按片段类别自动或手动跳过，支持「自动跳过一次」「仅在进度条显示」等模式，可设置最短片段时长。

**播放器内嵌入口**：投票与创建按钮直接内嵌在播放器控制栏，样式与官方图标一致；投票按钮仅在当前视频有片段时出现，切集自动清理。

**片段提交**：创建新片段、逐段投票，支持私人用户 ID 与调整步进长度。

**服务器节点**：内置节点目录与测速，可选择主节点与备用节点，也支持自定义服务器。

**统计与排行**：跳过次数、节省时间统计，以及全站贡献排行榜。

**设置入口**：哔哩哔哩「我的 - 设置 - 空降助手」，无桌面图标。

## 功能预览

设置入口、模块设置页与「模块信息」二级页的交互预览：

[点击查看设置页预览](https://htmlpreview.github.io/?https://raw.githubusercontent.com/zheshilimao/BiliSB/main/docs/preview/settings.html)

> 预览为 HTML 交互原型，非实机截图，支持深浅色切换。

## 下载

- [发布页 / GitHub Releases](https://github.com/zheshilimao/BiliSB/releases)

## 兼容说明

- 目标应用：哔哩哔哩 `tv.danmaku.bili`
- 适配版本：`9.22.0` 其他版本自测
- 需支持 libxposed API 102 的框架（LSPosed）

## 反馈与交流

- QQ：[1067667904](https://qm.qq.com/q/XoUR9Nbfos)
- GitHub Issues：欢迎在发布仓库提交问题

## 打赏

如果这个模块对你有用，可以随意打赏，支持后续更新。

<table>
<tr>
<td align="center">支付宝</td>
<td align="center">微信赞赏码</td>
</tr>
<tr>
<td><img src="docs/donate/alipay-qr.jpg" width="270"></td>
<td><img src="docs/donate/wechat-reward.png" width="270"></td>
</tr>
</table>

## 声明

- 本模块仅供个人学习交流使用，请支持正版内容。
- 功能参考开源项目 [BiliRoamingX](https://github.com/BiliRoamingX/BiliRoamingX)、[BilibiliSponsorBlock](https://github.com/hanydd/BilibiliSponsorBlock) 与 [server_list](https://github.com/BilibiliSponsorBlock/server_list)，感谢原作者及所有贡献者。
- 模块永久免费，请警惕倒卖、冒充作者与二次打包，请从上方渠道下载。

## 免责声明

- 本模块基于 Xposed 框架开发，会修改应用行为，可能导致应用异常或数据损失。
- 使用本模块可能违反哔哩哔哩用户服务协议，请自行确认使用场景合法合规，并自行承担账号与设备风险。
- 不保证功能效果，不对任何直接或间接损失负责。

## 许可证

本项目基于 [GPL-3.0](LICENSE) 协议开源，衍生作品需以相同协议发布并保留版权声明。
