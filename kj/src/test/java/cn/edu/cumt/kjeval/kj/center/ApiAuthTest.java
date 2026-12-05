package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.AccessPolicy;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.common.Wire;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 经真实 TCP 接口验证操作权限：未登录被拒、角色无权被拒、遥控须再次输入口令、操作人取自会话、每次操作写操作记录。 */
class ApiAuthTest {
    @Test
    void protectedOperationsNeedSessionRoleAndPassword(@TempDir Path tmp) throws Exception {
        UserStore users = new UserStore(List.of(UserStore.create("zb", "张值班", "值班员", "Zb@1"),
                UserStore.create("dd", "王调度", "调度主任", "Dd@1")));
        try (Historian h = new Historian(DemoMine.create("dev"), tmp, 92, 730);
             ApiServer api = new ApiServer(AccessPolicy.forMode(false), new Events())) {
            api.writeRoute("HANDLE", r -> Packet.ok().put("handler", r.str("_name", "")))
                    .writeRoute("REMOTE_CONTROL", r -> Packet.ok());
            api.users(users, h);
            api.start("127.0.0.1", 0);
            try (Socket s = new Socket("127.0.0.1", api.port());
                 DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
                 DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()))) {
                Function<Packet, Packet> call = p -> {
                    try {
                        Wire.write(out, p);
                        return Wire.read(in);
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                };
                assertTrue(call.apply(Packet.of("HANDLE").put("id", 1)).str("message", "").contains("请先登录"));
                assertFalse(call.apply(Packet.of("LOGIN").put("username", "zb").put("password", "bad")).isOk());
                String zb = call.apply(Packet.of("LOGIN").put("username", "zb").put("password", "Zb@1")).orThrow().str("token", "");
                Packet ok = call.apply(Packet.of("HANDLE").put("id", 1).put("handler", "冒名").put("token", zb));
                assertEquals("张值班", ok.str("handler", ""), "操作人取自会话，不能手填冒名");
                assertTrue(call.apply(Packet.of("REMOTE_CONTROL").put("token", zb).put("password", "Zb@1"))
                        .str("message", "").contains("无权"));
                String dd = call.apply(Packet.of("LOGIN").put("username", "dd").put("password", "Dd@1")).orThrow().str("token", "");
                assertTrue(call.apply(Packet.of("REMOTE_CONTROL").put("token", dd)).str("message", "").contains("口令"),
                        "遥控须再次输入口令");
                assertTrue(call.apply(Packet.of("REMOTE_CONTROL").put("token", dd).put("password", "Dd@1")).isOk());
                assertTrue(call.apply(Packet.of("WHOAMI").put("token", dd)).str("role", "").equals("调度主任"));
            }
            List<Historian.Op> ops = h.ops(0, Long.MAX_VALUE);
            assertEquals(8, ops.size(), "未登录、登录失败、登录×2、处置、无权、口令错误、遥控成功");
            assertEquals(2, ops.stream().filter(o -> o.ok() && !o.op().equals("LOGIN")).count());
        }
    }
}
