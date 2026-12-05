package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.stage.Stage;

/** 各页面共用的对象：矿井配置、查询客户端、提示栏、外壳与窗口，以及最近一次实时快照。 */
final class AppContext {
    final MineConfig mine;
    final Api api;
    final Label toast;
    final AppShell shell;
    final Stage stage;
    volatile JsonNode lastRegions;

    AppContext(MineConfig mine, Api api, Label toast, AppShell shell, Stage stage) {
        this.mine = mine;
        this.api = api;
        this.toast = toast;
        this.shell = shell;
        this.stage = stage;
    }

    static String regionLabel(RegionConfig r) {
        return r.id() + " " + r.name();
    }

    RegionConfig selectedRegion(ComboBox<String> box) {
        String v = box.getValue();
        int id = v == null ? mine.regions().get(0).id() : Integer.parseInt(v.split(" ")[0]);
        return mine.region(id);
    }

    /** 最近快照中某测点的值，没有时为 NaN。 */
    double pointValue(int region, String id) {
        JsonNode regions = lastRegions;
        if (regions == null) {
            return Double.NaN;
        }
        for (JsonNode r : regions) {
            if (r.get("region").asInt() == region) {
                for (JsonNode p : r.get("points")) {
                    if (id.equals(p.get("id").asText())) {
                        return p.path("value").asDouble();
                    }
                }
            }
        }
        return Double.NaN;
    }
}
