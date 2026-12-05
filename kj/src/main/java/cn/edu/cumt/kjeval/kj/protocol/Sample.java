package cn.edu.cumt.kjeval.kj.protocol;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;

/**
 * 分站的一次采样（每秒一次），既用于实时数据应答，也用于断线缓存与续传。
 *
 * @param seq    采样序号（分站内单调递增）
 * @param time   采样时间（毫秒）
 * @param values 各测点数值（按区域配置中的测点顺序）
 * @param status 各测点状态字节（138 号文表 7：bit0 报警、bit1 断电、bit2 标校、bit3 超量程、
 *               bit4 分站故障、bit5 不巡检、bit6 暂停、bit7 传感器故障）
 * @param relays 各断电器状态：bit0 供电（1）/断电（0），bit1 馈电有电，bit2 局扇闭锁
 */
public record Sample(long seq, long time, float[] values, byte[] status, byte[] relays) {
    public void write(DataOutputStream o) throws IOException {
        o.writeInt((int) seq);
        o.writeLong(time);
        o.writeByte(values.length);
        for (int i = 0; i < values.length; i++) {
            o.writeFloat(values[i]);
            o.writeByte(status[i]);
        }
        o.writeByte(relays.length);
        o.write(relays);
    }

    /**
     * 读取并校验测点数、断电器数与区域配置一致；不一致或载荷不完整时抛出 {@link KjFrameException}，
     * 防止错位的数组进入实时库后在报警判定等处越界。
     */
    public static Sample read(DataInputStream in, int points, int relays) throws IOException {
        Sample s;
        try {
            s = read(in);
        } catch (EOFException e) {
            throw new KjFrameException("采样载荷不完整");
        }
        if (s.values().length != points || s.relays().length != relays) {
            throw new KjFrameException("采样与配置不符：测点 " + s.values().length + "/" + points + "，断电器 "
                    + s.relays().length + "/" + relays);
        }
        return s;
    }

    public static Sample read(DataInputStream in) throws IOException {
        long seq = in.readInt() & 0xFFFFFFFFL;
        long time = in.readLong();
        int n = in.readUnsignedByte();
        float[] v = new float[n];
        byte[] s = new byte[n];
        for (int i = 0; i < n; i++) {
            v[i] = in.readFloat();
            s[i] = in.readByte();
        }
        int m = in.readUnsignedByte();
        byte[] r = new byte[m];
        in.readFully(r);
        return new Sample(seq, time, v, s, r);
    }
}
