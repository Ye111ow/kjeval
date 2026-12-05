package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.kj.upload.UploadWriter;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/**
 * 联网上传调度（安监总厅规划〔2016〕138号）：启动时生成测点定义 CDDY；之后每 10s 生成实时数据 SSSJ、
 * 开关量变化 KGBH、报警异常 YCBJ，每 5 分钟生成五分钟数据 WFSJ。只在本机为工作主机时运行。
 */
final class UploadScheduler {
    private final UploadWriter upload;
    private final RealtimeStore store;
    private final AlarmBook alarms;
    private final Events events;
    private final BooleanSupplier working;

    UploadScheduler(UploadWriter upload, RealtimeStore store, AlarmBook alarms, Events events, BooleanSupplier working) {
        this.upload = upload;
        this.store = store;
        this.alarms = alarms;
        this.events = events;
        this.working = working;
    }

    void start() {
        Thread.ofPlatform().daemon().name("upload").start(this::loop);
    }

    private void loop() {
        try {
            upload.writeCddy(System.currentTimeMillis());
            events.add("上传", 0, "生成测点定义文件 CDDY，目录 " + upload.dir());
        } catch (IOException e) {
            events.add("上传", 0, "CDDY 生成失败：" + e.getMessage());
        }
        long lastFive = System.currentTimeMillis() / 300_000 * 300_000;
        while (working.getAsBoolean()) {
            Pause.sleep(10_000 - System.currentTimeMillis() % 10_000);
            long now = System.currentTimeMillis();
            try {
                upload.writeSssj(now, store);
                upload.writeKgbh(now);
                upload.writeYcbj(now, alarms);
                long five = now / 300_000 * 300_000;
                if (five > lastFive) {
                    upload.writeWfsj(lastFive, five, store);
                    lastFive = five;
                }
            } catch (IOException e) {
                events.add("上传", 0, "上传文件生成失败：" + e.getMessage());
            }
        }
    }
}
