package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Packet;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 一次刷新得到的中心站数据。
 *
 * @param statusA   主机 A 状态（不可达时为 null）
 * @param statusB   主机 B 状态（不可达时为 null）
 * @param snapshot  工作主机的实时快照（没有工作主机时为 null）
 * @param events    自上次以来的新事件（可能为 null）
 * @param role      工作主机名称，例如“主机 A”；没有时为“无”
 */
record LiveData(Packet statusA, Packet statusB, Packet snapshot, JsonNode events, String role) {
    JsonNode regions() {
        return snapshot == null ? null : snapshot.node("regions");
    }
}
