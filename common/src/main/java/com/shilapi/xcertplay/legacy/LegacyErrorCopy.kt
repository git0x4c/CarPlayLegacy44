package com.shilapi.xcertplay.legacy

import com.shilapi.xcertplay.network.CarHotspotFailure

/**
 * Human-readable Chinese explanations and next-step guidance for legacy head unit errors so
 * offline drivers never face raw enum names like CONFIGURATION_UNAVAILABLE.
 */
internal object LegacyErrorCopy {
    data class Explained(val summary: String, val suggestion: String, val canManualHotspot: Boolean = false)

    fun forHotspotFailure(reason: CarHotspotFailure): Explained = when (reason) {
        CarHotspotFailure.CONFIGURATION_UNAVAILABLE -> Explained(
            summary = "车机固件未返回热点名称/密码",
            suggestion = "部分老车机 ROM 屏蔽了系统热点配置接口，可点下方“手动填写热点”直接输入原厂热点名称与密码。",
            canManualHotspot = true,
        )
        CarHotspotFailure.UNSUPPORTED_CONFIGURATION -> Explained(
            summary = "车机热点加密格式不受支持或密码被系统隐藏（显示为 ****）",
            suggestion = "请确认车机热点设为 WPA2 加密（8–63 位密码）或开放热点，也可直接手动填写热点信息。",
            canManualHotspot = true,
        )
        CarHotspotFailure.PERMISSION_DENIED -> Explained(
            summary = "车机系统拒绝了读取/切换热点权限",
            suggestion = "请到车机原厂设置手动打开热点，再点“手动填写热点”录入名称与密码即可正常连接。",
            canManualHotspot = true,
        )
        CarHotspotFailure.STATE_UNAVAILABLE -> Explained(
            summary = "无法读取当前热点开关状态",
            suggestion = "请先在车机系统设置中手动打开热点，再返回连接。",
            canManualHotspot = true,
        )
        CarHotspotFailure.STATE_TRANSITION_IN_PROGRESS -> Explained(
            summary = "车机热点正在切换开关中",
            suggestion = "请稍等 3 秒后再重试。",
        )
        CarHotspotFailure.FIRMWARE_REPORTED_FAILURE -> Explained(
            summary = "车机无线模块报告开启热点失败",
            suggestion = "可能是 Wi-Fi 客户端占用了无线模块：请先关闭车机 Wi-Fi，或在设置中开启“开热点前自动关闭 Wi-Fi”后再试。",
        )
        CarHotspotFailure.REQUEST_REJECTED -> Explained(
            summary = "系统拒绝了自动开启热点请求",
            suggestion = "请检查车机 Wi-Fi 是否已关闭，或在车机原厂设置中手动开启热点。",
        )
        CarHotspotFailure.START_TIMED_OUT -> Explained(
            summary = "等待车机热点开启超时",
            suggestion = "请到车机原厂设置确认热点是否已打开；冷启动刚开机时可适当调大“开机自启延迟”。",
        )
        CarHotspotFailure.OPERATION_CANCELLED, CarHotspotFailure.OPERATION_INTERRUPTED -> Explained(
            summary = "热点操作已取消或被中断",
            suggestion = "可直接重新点击尝试。",
        )
        CarHotspotFailure.OPERATION_FAILED -> Explained(
            summary = "车机热点接口调用失败",
            suggestion = "请在原厂设置手动开启热点；如无法自动读取名称密码，请使用“手动填写热点”。",
            canManualHotspot = true,
        )
    }
}
