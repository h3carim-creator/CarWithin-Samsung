package com.cfmoto.carwithin;

/** Name families suggest a protocol; the P2P controller still verifies the full selected identity. */
public final class DeviceCatalog {
    private DeviceCatalog() {}
    public static boolean zeehoCandidate(String name) {
        return name!=null && name.matches("ZEEHO-[A-Fa-f0-9]{6}");
    }
    /** 春风 CFMOTO 仪表：P2P 名形如 DIRECT-go-CFMOTO-XXXXXX 或直接 CFMOTO-XXXXXX。 */
    public static boolean cfmotoCandidate(String name) {
        if (name == null) return false;
        String upper = name.toUpperCase(java.util.Locale.ROOT);
        // P2P 设备名：CFMOTO-XXXXXX（含 DIRECT-go- 前缀）。
        if (name.matches("(DIRECT-[^-]+-)?CFMOTO-[A-Za-z0-9]{4,8}") || upper.contains("CFMOTO")) return true;
        // 协议层 0x10010 自报的 HUName 是仪表【型号名】而非 P2P 名：450CLC 圆屏报 CFDL16-6AQV。
        // P2P 层已核对过真实身份，这里只放行 CFDL 系列型号，对齐 iPhone 原版（只校验 HUID、不卡 HUName）。
        return upper.matches("CFDL[0-9]{1,4}(-[A-Za-z0-9]{1,10})?");
    }
}
