package cn.edu.cumt.kjeval.kj.center;

/** 线程休眠的小工具（被中断时恢复中断标志）。 */
final class Pause {
    private Pause() {
    }

    static void sleep(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
