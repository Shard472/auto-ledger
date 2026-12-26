package com.dsh.autoledger;

import java.util.Locale;

/** Offline hints, never a claim about OEM permission state. */
final class GuidePolicy {
    static boolean offer(boolean seen, boolean previouslyEnabled, boolean enabled) {
        return !seen && !previouslyEnabled && !enabled;
    }

    static final class Tips {
        final String name, text;
        Tips(String name, String text) { this.name = name; this.text = text; }
    }

    static Tips tips(String brand, String maker) {
        String key = (brand + " " + maker).toLowerCase(Locale.ROOT);
        if (key.contains("iqoo") || key.contains("vivo"))
            return new Tips("vivo / iQOO",
                "1　设置 → 电池 → 后台耗电管理 → 小账，按需选「允许后台高耗电」。\n"
              + "2　在设置中搜索「自启动」，如有小账，可允许自启动。\n"
              + "3　在多任务界面下拉小账卡片，或从卡片菜单选择锁定。");
        if (key.contains("xiaomi") || key.contains("redmi") || key.contains("poco"))
            return new Tips("小米 / Redmi / POCO",
                "在设置中搜索「自启动」，找到小账。检查小账的省电策略，如后台经常中断，可试用「无限制」。多任务卡片如有锁定选项，也可按需使用。");
        if (key.contains("oppo") || key.contains("oneplus") || key.contains("realme"))
            return new Tips("OPPO / 一加 / realme",
                "在设置中搜索「应用耗电管理」或「后台活动」，检查小账能否在后台运行。如有「自启动管理」，可按需允许小账自启动。");
        if (key.contains("honor") || key.contains("huawei"))
            return new Tips(key.contains("honor") ? "荣耀" : "华为",
                "在设置中搜索「应用启动管理」，找到小账。如有手动管理，可按需允许自启动和后台活动。");
        if (key.contains("samsung"))
            return new Tips("三星", "在电池设置中搜索「后台使用限制」。检查小账是否加入了休眠或深度休眠应用列表，如有需要可移出。");
        if (key.contains("google") || key.contains("pixel"))
            return new Tips("Pixel", "长按小账图标 → 应用信息 → 应用耗电量，检查是否允许后台使用。后台频繁中断时再考虑放宽限制。");
        return new Tips("通用", "长按小账图标进入应用信息，查看电池和后台运行限制。也可在系统设置中搜索「自启动」或「后台活动」。");
    }
}
