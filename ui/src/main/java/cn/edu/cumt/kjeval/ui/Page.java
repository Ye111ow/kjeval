package cn.edu.cumt.kjeval.ui;

import javafx.scene.layout.VBox;

/** 桌面端的一页。 */
interface Page {
    /** 构建页面（只调用一次）。 */
    VBox view();

    /** 每 2 秒收到一次中心站数据（所有页面都会收到，用于更新不需要额外请求的部分）。 */
    default void onData(LiveData d) {
    }

    /** 页面可见时周期调用，用于需要额外请求的数据（曲线、链路时序、台账等）。 */
    default void refresh() {
    }
}
