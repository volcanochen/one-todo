package com.onyx.jdreadnotes;

/** HA 的一个可控实体。字段保持简单，避免依赖高版本 API（移植自 jdread-ha 项目）。 */
public class HaEntity {
    public final String id;       // light.living_room
    public final String domain;   // light
    public final String name;     // friendly_name 或 id 后半段
    public String state;          // on / off / open / closed ...
    public String action;         // 点击时调用的服务名，如 toggle / open_cover

    public HaEntity(String id, String domain, String name, String state, String action) {
        this.id = id;
        this.domain = domain;
        this.name = name;
        this.state = state;
        this.action = action;
    }

    /** 决定是否把该实体显示成一个按钮，以及按钮点击后调用哪个 service。 */
    public static HaEntity fromJson(org.json.JSONObject o) {
        String id = o.optString("entity_id", "");
        int dot = id.indexOf('.');
        if (dot <= 0) return null;
        String domain = id.substring(0, dot);

        String action = actionFor(domain);
        if (action == null) return null; // 不可控领域直接过滤掉，节省 E-Ink 刷新

        String state = o.optString("state", "unknown");
        org.json.JSONObject attrs = o.optJSONObject("attributes");
        String name = "";
        if (attrs != null) name = attrs.optString("friendly_name", "");
        if (name == null || name.length() == 0) name = id.substring(dot + 1).replace('_', ' ');

        // 对 cover / lock 这类领域，动作随当前状态变化
        if ("cover".equals(domain)) {
            action = "open".equalsIgnoreCase(state) ? "close_cover" : "open_cover";
        } else if ("lock".equals(domain)) {
            action = "locked".equalsIgnoreCase(state) ? "unlock" : "lock";
        }
        return new HaEntity(id, domain, name, state, action);
    }

    private static String actionFor(String domain) {
        if ("light".equals(domain) || "switch".equals(domain) || "fan".equals(domain)
                || "input_boolean".equals(domain) || "media_player".equals(domain)) {
            return "toggle";
        }
        if ("cover".equals(domain) || "lock".equals(domain)) return ""; // 运行时按状态决定
        if ("scene".equals(domain) || "script".equals(domain) || "automation".equals(domain)) {
            return "turn_on";
        }
        if ("climate".equals(domain)) return "toggle";
        return null; // sensor / binary_sensor / person 等只读领域不显示
    }

    /** 用于在按钮上显示的中文状态。 */
    public String stateLabel() {
        String s = state == null ? "" : state.toLowerCase();
        if ("on".equals(s) || "open".equals(s) || "locked".equals(s) || "playing".equals(s)) return "开";
        if ("off".equals(s) || "closed".equals(s) || "unlocked".equals(s) || "idle".equals(s)
                || "paused".equals(s)) return "关";
        if ("unavailable".equals(s)) return "离线";
        if ("unknown".equals(s)) return "未知";
        return state;
    }

    public boolean isOn() {
        String s = state == null ? "" : state.toLowerCase();
        return "on".equals(s) || "open".equals(s) || "locked".equals(s) || "playing".equals(s)
                || "home".equals(s);
    }

    /** 实体离线（设备不在线/集成未连接），页面上置灰不可点。 */
    public boolean isUnavailable() {
        return "unavailable".equalsIgnoreCase(state) || "unknown".equalsIgnoreCase(state);
    }
}
