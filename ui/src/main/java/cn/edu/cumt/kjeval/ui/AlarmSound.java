package cn.edu.cumt.kjeval.ui;

import com.fasterxml.jackson.databind.JsonNode;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.util.HashSet;
import java.util.Set;

/**
 * 声音报警（AQ 6201—2019 第5.6.12.1条）：模拟量超限（报警或断电）、馈电异常（断电命令与馈电状态不符）时发出声响，点击后关闭。
 * 出现新的报警对象时重新响起；没有声卡（如无头截图环境）时只保留界面上的光报警。
 */
final class AlarmSound {
    private Set<String> known = new HashSet<>();
    private volatile boolean ringing;
    private volatile boolean audio = true;
    private int active;

    AlarmSound() {
        Thread t = new Thread(this::loop, "alarm-sound");
        t.setDaemon(true);
        t.start();
    }

    /** 由实时快照计算当前报警对象；出现新对象时开始鸣响。返回当前报警对象数。 */
    int update(JsonNode regions) {
        Set<String> now = new HashSet<>();
        if (regions != null) {
            for (JsonNode r : regions) {
                for (JsonNode p : r.path("points")) {
                    if ((p.path("status").asInt() & 0x03) != 0) {
                        now.add(r.path("region").asText() + "/" + p.path("id").asText());
                    }
                }
                for (JsonNode k : r.path("relays")) {
                    if (k.path("power").asBoolean() != k.path("feed").asBoolean()) {
                        now.add(r.path("region").asText() + "/" + k.path("id").asText() + "/feed");
                    }
                }
            }
        }
        for (String k : now) {
            if (!known.contains(k)) {
                ringing = true;
                break;
            }
        }
        if (now.isEmpty()) {
            ringing = false;
        }
        known = now;
        active = now.size();
        return active;
    }

    boolean ringing() {
        return ringing;
    }

    /** 值班员点击后关闭声音（光报警保留到报警解除）。 */
    void silence() {
        ringing = false;
    }

    private void loop() {
        while (true) {
            if (ringing && audio) {
                beep();
            }
            try {
                Thread.sleep(1200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void beep() {
        float rate = 8000;
        byte[] buf = new byte[(int) (rate * 0.35)];
        for (int i = 0; i < buf.length; i++) {
            double f = i < buf.length / 2 ? 880 : 660;
            buf[i] = (byte) (Math.sin(2 * Math.PI * f * i / rate) * 90);
        }
        try (SourceDataLine line = AudioSystem.getSourceDataLine(new AudioFormat(rate, 8, 1, true, false))) {
            line.open();
            line.start();
            line.write(buf, 0, buf.length);
            line.drain();
        } catch (Exception | LinkageError e) {
            audio = false;
        }
    }
}
