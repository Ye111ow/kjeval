package cn.edu.cumt.kjeval.kj.model;

import java.util.List;

/**
 * 甲烷风电闭锁配置（AQ 6201—2019 第 5.5.2.2 条 a)～f)，已核对正式本原文；报批稿条号相同）：
 * 局部通风机停转时切断被控设备电源；局部通风机停转且甲烷 &gt;3.0% 时闭锁局部通风机不能启动，甲烷 &lt;1.5% 自动解锁。
 *
 * @param fanPoint     局部通风机开停测点
 * @param methanePoint 掘进工作面甲烷测点
 * @param cutRelays    局部通风机停转时断电的断电器
 * @param fanRelay     局部通风机控制断电器
 */
public record WindLock(String fanPoint, String methanePoint, List<String> cutRelays, String fanRelay) {
    public static final double LOCK_ABOVE = 3.0;
    public static final double UNLOCK_BELOW = 1.5;
}
