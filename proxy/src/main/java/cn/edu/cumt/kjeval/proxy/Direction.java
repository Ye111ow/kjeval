package cn.edu.cumt.kjeval.proxy;

/** 数据流方向：UP 为客户端到服务端，DOWN 为服务端到客户端。 */
public enum Direction {
    UP, DOWN;

    public String arrow() {
        return this == UP ? "C→S" : "S→C";
    }
}
