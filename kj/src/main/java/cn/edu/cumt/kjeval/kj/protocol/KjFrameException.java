package cn.edu.cumt.kjeval.kj.protocol;

import java.io.IOException;

/**
 * 单帧错误（长度非法、未知帧类型、CRC 校验失败、载荷与配置不符）。与链路错误（连接关闭、读超时）区分：
 * 单帧错误只丢弃这一帧并重新找同步头，链路仍可继续使用；连续多帧出错才说明链路有问题。
 */
public class KjFrameException extends IOException {
    private static final long serialVersionUID = 1L;

    public KjFrameException(String message) {
        super(message);
    }
}
