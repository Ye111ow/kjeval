package cn.edu.cumt.kjeval.kj.station;

import cn.edu.cumt.kjeval.common.AccessPolicy;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.common.Wire;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;

/**
 * 分站测试接口（测评台架使用，现场部署应关闭）：注入测点值（相当于通标准气样，带标校状态位）、模拟传感器断线、
 * 启停局部通风机、模拟馈电传感器卡滞、订阅断电器与馈电事件、查询分站内部状态。
 * 只接受白名单网段或本机的连接，拒绝与接受都写审计日志。
 */
final class TestPort {
    private final Substation st;
    private final AccessPolicy access;

    TestPort(Substation st, AccessPolicy access) {
        this.st = st;
        this.access = access;
    }

    void serve(Socket s) {
        if (!access.allows(s.getInetAddress())) {
            Substation.log("审计：拒绝来自 " + s.getInetAddress().getHostAddress() + " 的测试接口连接（白名单 " + access + "）");
            try {
                s.close();
            } catch (IOException ignored) {
                // 已关闭
            }
            return;
        }
        Substation.log("审计：测试接口连接来自 " + s.getInetAddress().getHostAddress());
        try (s; DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()))) {
            while (st.running()) {
                Packet req = Wire.read(in);
                Packet resp;
                try {
                    resp = handle(req, out);
                } catch (RuntimeException e) {
                    resp = Packet.error(e.getMessage());
                }
                if (resp != null) {
                    Wire.write(out, resp);
                }
            }
        } catch (IOException ignored) {
            // 测评端断开
        } finally {
            st.dropDeadSubscribers();
        }
    }

    private Packet handle(Packet req, DataOutputStream out) {
        switch (req.op()) {
            case "INJECT" -> {
                st.inject(req.str("point"), Double.parseDouble(req.str("value")));
                return Packet.ok().put("t", System.currentTimeMillis());
            }
            case "CLEAR" -> {
                st.clearInjection(req.str("point"));
                return Packet.ok();
            }
            case "FAULT" -> {
                st.sensorFault(req.str("point"), Boolean.parseBoolean(req.str("on", "true")));
                return Packet.ok().put("t", System.currentTimeMillis());
            }
            case "FAN" -> {
                boolean on = Boolean.parseBoolean(req.str("on", "true"));
                if (!st.fan(on)) {
                    return Packet.error("局部通风机已被闭锁，不能启动（甲烷未降到1.5%以下）");
                }
                return Packet.ok().put("t", System.currentTimeMillis());
            }
            case "FEED_STUCK" -> {
                st.feedStuck(req.str("relay"), Boolean.parseBoolean(req.str("on", "true")));
                return Packet.ok();
            }
            case "SUBSCRIBE" -> {
                st.subscribe(out);
                return Packet.ok().put("region", st.regionId());
            }
            case "HW" -> {
                return Packet.ok().putObject("devices", st.hardwareStatus());
            }
            case "STATE" -> {
                return st.state();
            }
            default -> {
                return Packet.error("不支持的测试命令：" + req.op());
            }
        }
    }
}
