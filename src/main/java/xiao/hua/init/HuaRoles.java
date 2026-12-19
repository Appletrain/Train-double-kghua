package xiao.hua.init;

import xiao.hua.Huarolemods;
import xiao.hua.roles.VengeanceAgent;

public class HuaRoles {
    public static VengeanceAgent VENGEANCE_AGENT;

    public static synchronized void register() {
        if (VENGEANCE_AGENT != null) return;
        Huarolemods.LOGGER.info("Registering HuaRoleMods roles...");
        VENGEANCE_AGENT = new VengeanceAgent();
        VENGEANCE_AGENT.setComponentKey(Huarolemods.VENGEANCE_AGENT_COMPONENT);
        Huarolemods.LOGGER.info("HuaRoleMods roles registered successfully!");
    }
}
