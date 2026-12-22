package com.gameplatform.clouddrive.extension;

import lombok.Data;

import java.io.Serializable;

/**
 * 云盘账号 spec（ADR-0024）。
 *
 * @author GamePlatform
 * @version 1.0.0
 */
@Data
public class CloudAccountSpec implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Provider 类型：baidu / bdpan / quark / uc / aliyun / cloud189 / xunlei / yun139 / openlist */
    private String providerType;

    /** 展示名（缺省用 name） */
    private String displayName;

    /** ProviderSettings 全字段 JSON（AES 密文，主应用 AesUtil；接口永不回显） */
    private String settingsCipher;

    /**
     * 宿主侧起始目录（账号内路径，{@code "/"} = 整盘）。
     * <p>与 Provider settings 的 root 字段解耦：settings 保留账号根，浏览始终按路径寻址；
     * ID 型 Provider 仅在重建挂载时把该路径解析成 Provider 原生根值。</p>
     */
    private String rootPath = "/";

    /** 凭证脱敏提示（尾号），供列表展示 */
    private String credentialHint;

    /**
     * 账号来源：MANUAL（人工录入，默认）或 OPENLIST_SYNC（从 OpenList 聚合同步）。
     * 同步账号的凭证由聚合侧维护，本表只做展示镜像，不接受重贴凭证/起始目录修改。
     */
    private String source = "MANUAL";

    /** 同步账号的聚合实例 id（source=OPENLIST_SYNC 时有效） */
    private String sourceId;

    /** 同步账号挂载起始目录的可读别名（展示用，可为空） */
    private String rootLabel;

    /**
     * 显式挂载路径（同步账号沿用 OpenList 的 mount_path，如 /quark_media）。
     * 为空时使用默认挂载 {@code /{providerType}/{name}}。
     */
    private String mountPath;

    /** 备注 */
    private String remark;
}
