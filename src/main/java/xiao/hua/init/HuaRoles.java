package xiao.hua.init;

import xiao.hua.Huarolemods;
import xiao.hua.roles.VengeanceAgent;

public class HuaRoles {
    public static VengeanceAgent VENGEANCE_AGENT;

    public static void register() {
        Huarolemods.LOGGER.info("Registering HuaRoleMods roles...");
        VENGEANCE_AGENT = new VengeanceAgent();
        VENGEANCE_AGENT.setComponentKey(Huarolemods.VENGEANCE_AGENT_COMPONENT);
        VENGEANCE_AGENT.registerAs(VengeanceAgent.ID);
        Huarolemods.LOGGER.info("HuaRoleMods roles registered successfully!");
    }
}
