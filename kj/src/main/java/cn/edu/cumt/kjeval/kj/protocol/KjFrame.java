package cn.edu.cumt.kjeval.kj.protocol;

/** 一帧报文。 */
public record KjFrame(FrameType type, int station, int seq, byte[] payload) {
    public KjFrame {
        payload = payload == null ? new byte[0] : payload;
    }
}
