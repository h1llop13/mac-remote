package dev.h1llop.macremote;

import java.util.*;

final class Alerts {
    private Alerts() { }
    static List<Map<String,String>> create(Config config, Map<String,Object> computer,
                                           Map<String,Object> battery, Map<String,Object> project) {
        List<Map<String,String>> result=new ArrayList<>();
        if (Boolean.TRUE.equals(battery.get("available")) && battery.get("percent") instanceof Number percent
                && percent.intValue()<=config.lowBatteryPercent() && Boolean.FALSE.equals(battery.get("pluggedIn")))
            result.add(Map.of("id","low-battery","message","Низкий заряд: "+percent.intValue()+"%. Подключи питание."));
        if (computer.get("diskFreeBytes") instanceof Number free && free.longValue()<config.lowDiskBytes())
            result.add(Map.of("id","low-disk","message","На диске загрузок осталось меньше "+config.lowDiskBytes()/1024/1024/1024+" ГБ."));
        if ("unavailable".equals(project.get("state")))
            result.add(Map.of("id","project-unavailable","message",project.get("message").toString()));
        return result;
    }
}
