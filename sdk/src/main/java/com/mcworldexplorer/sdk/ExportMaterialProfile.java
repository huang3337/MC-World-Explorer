package com.mcworldexplorer.sdk;

/**
 * 3D 场景导出材质配置档，控制 glTF 2.0 材质的 PBR 参数与静态自发光输出行为。
 */
public enum ExportMaterialProfile {
    /**
     * 标准导出模式（默认）：与 0.9.0–0.9.1 完全一致（metallicFactor=0.0、roughnessFactor=1.0、无自发光与材质扩展）。
     */
    STANDARD,

    /**
     * 增强 PBR 与静态自发光模式：输出基于方块属性的金属度/粗糙度分级以及静态自发光（emissiveFactor / emissiveTexture / KHR_materials_emissive_strength）。
     */
    ENHANCED_PBR
}
