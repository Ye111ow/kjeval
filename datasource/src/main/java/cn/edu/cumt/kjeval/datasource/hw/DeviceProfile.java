package cn.edu.cumt.kjeval.datasource.hw;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 设备模板（同一型号设备共用，参照 EdgeX device profile、ThingsBoard device profile）。
 *
 * @param id        模板编号，如 IO-MODULE-8AI
 * @param name      名称
 * @param category  类别：传感器、分站、断电控制器、I/O 模块、协议转换网关
 * @param vendor    厂商
 * @param model     型号
 * @param signal    信号制式，如 “4～20mA→Modbus”“200～1000Hz”“RS485/Modbus RTU”
 * @param basis     依据，如标准条款
 * @param resources 点位
 */
public record DeviceProfile(String id, String name, String category, String vendor, String model, String signal,
                            String basis, List<Resource> resources) {
    public DeviceProfile {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("设备模板缺少 id");
        }
        resources = resources == null ? List.of() : List.copyOf(resources);
        Set<String> names = new HashSet<>();
        for (Resource r : resources) {
            if (!names.add(r.name())) {
                throw new IllegalArgumentException("设备模板 " + id + " 中点位名重复：" + r.name());
            }
        }
    }

    public Resource resource(String name) {
        return resources.stream().filter(r -> r.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("设备模板 " + id + " 没有点位 " + name));
    }
}
